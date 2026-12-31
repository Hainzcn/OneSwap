package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.CombatScene.Glyph;
import com.oneswap.core.CombatScene;
import com.oneswap.core.CombatVitals;
import com.oneswap.core.CombatScene.Mark;
import com.oneswap.core.MaceWindow;
import com.oneswap.gui.HudLayout.Layer;
import com.oneswap.gui.HudLayout.Shape;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.ColorHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 中心框、符号、填充与选区共用同一视觉尺寸。动画不延长触发和就绪状态。 */
final class TargetFrames {
    private static final float BASE = 5;
    private static final float HOVER = 7;
    private static final float MELEE = 9;
    private static final float CLOSED = MELEE + 2;

    private final Map<UUID, Scale> animation = new HashMap<>();
    private final Set<UUID> edges = new HashSet<>();
    private final Set<UUID> active = new HashSet<>();
    private final Set<UUID> frameHits = new HashSet<>();
    private final Set<UUID> hitsView = Collections.unmodifiableSet(frameHits);
    private long session = -1;

    Set<UUID> frameHits(CombatScene scene) {
        return scene != null && session == scene.session() ? hitsView : Set.of();
    }

    void reset() {
        animation.clear();
        active.clear();
        frameHits.clear();
        edges.clear();
    }

    void draw(DrawContext draw, ForecastHud hud, CombatFrame sample, long now, OneSwapConfig cfg) {
        var scene = sample.scene();
        float progress = sample.progress();
        if (session != scene.session()) {
            reset();
            session = scene.session();
        }
        edges.retainAll(scene.locks());
        active.clear();
        frameHits.clear();
        int width = draw.getScaledWindowWidth(), height = draw.getScaledWindowHeight();
        for (var target : sample.targets()) {
            var mark = target.mark();
            var center = target.center();
            var point = target.predicted();
            boolean assisted = target.assist() != null;
            boolean locked = target.locked();
            var current = hud.world(center);
            if (locked && !inside(current, width, height, 100)) {
                var edge = hud.bearing(center);
                if (edge != null && edge.edge() && outside(current, width, height, edges.contains(mark.uuid()))) {
                    edges.add(mark.uuid());
                    edge = sample.arcs().arrow(edge, width, height);
                    var x = edge.x();
                    var y = edge.y();
                    double bearing = Math.atan2(y - height / 2, x - width / 2);
                    hud.layout.add(mark.uuid(), assisted ? Layer.ASSIST : Layer.LOCK, mark.red() ? 0 : 1,
                            List.of(Shape.square(x, y, 17)),
                            () -> CombatHud.chevron(draw, x, y, bearing, 0xFF000000 | mark.style().baseRgb()));
                }
                continue;
            }
            edges.remove(mark.uuid());
            var prediction = point == null ? null : hud.world(point);
            boolean projected = point != null && (!locked || inside(prediction, width, height, 100));
            var pixel = projected ? prediction : current;
            var details = mark.details();
            int range = assisted || locked || details.primary() || details.hover() || details.timing() != null
                    ? 100 : cfg.markerView;
            if (!inside(pixel, width, height, range)) continue;
            var timing = details.timing();
            boolean melee = mark.style().size() == MELEE;
            var scale = Scale.transition(animation.get(mark.uuid()), mark.id(), mark.style().size(), mark.state().aiming(), now);
            float size = scale.size(now);
            if (mark.visible() && intersectsCursor(pixel, size, width, height)) frameHits.add(mark.uuid());
            if (size > BASE || scale.goal > BASE) {
                active.add(mark.uuid());
                animation.put(mark.uuid(), scale);
            }
            var layer = priority(mark, assisted, locked);
            double order = timing == null ? 0 : timing.enter();
            var vitals = details.vitals();
            boolean tip = details.assist() == null ? locked : assisted;
            var shapes = bounds(pixel, size, tip, melee, timing, progress);
            if (vitals != null) shapes.add(new Shape(pixel.x(), pixel.y() + size / 2 + 3, 8, 1, false));
            int color = frameColor(mark, size, progress, cfg.showHiddenEnemies());
            hud.layout.add(mark.uuid(), layer, order, shapes, () -> {
                paint(draw, mark, pixel, size, color, tip, melee, timing, progress);
                if (vitals != null) vitals(draw, pixel, size, vitals);
            });
        }
        animation.keySet().retainAll(active);
    }

    static boolean outside(AimProjection.Pixel p, int width, int height, boolean prior) {
        return p == null || !inside(p, width, height, 100) && (prior || p.x() < -1 || p.x() > width + 1
                || p.y() < -1 || p.y() > height + 1);
    }

    static Layer priority(Mark mark, boolean assisted, boolean locked) {
        if (assisted) return Layer.ASSIST;
        var timing = mark.details().timing();
        if (timing != null && (timing.actual() || timing.enter() <= timing.lead() + 1)) return Layer.IMMINENT;
        if (locked) return Layer.LOCK;
        if (mark.details().primary() || timing != null) return Layer.PRIMARY;
        if (mark.details().hover() || mark.details().recent()) return Layer.HOVER;
        return mark.red() ? Layer.RED : mark.state().warned() ? Layer.YELLOW : Layer.NORMAL;
    }

    record Scale(int id, float start, int goal, long since, int millis) {
        static Scale transition(Scale old, int id, int goal, boolean threat, long now) {
            if (old != null && old.id == id && old.goal == goal) return old;
            float prior = old == null || old.id != id ? BASE : old.size(now);
            int duration = goal == MELEE ? 0 : goal < prior ? 100 : threat ? 50 : 70;
            return new Scale(id, prior, goal, now, duration);
        }

        float size(long now) {
            float t = millis == 0 ? 1 : Math.clamp((now - since) / (millis * 1_000_000f), 0, 1);
            return start + (goal - start) * t;
        }
    }

    static int frameColor(Mark mark, float size, float progress, boolean redWalls) {
        var style = mark.style();
        int alpha = opacity(size, mark.style().solid());
        int base = alpha << 24 | style.baseRgb();
        if (mark.state().bowTicks() == 0) return alpha << 24 | style.rgb();
        int rest = mark.visible() || mark.red() && redWalls ? base : style.rgb();
        return ColorHelper.lerp(mark.state().strength(progress), rest, 0xFF000000 | style.rgb());
    }

    static int fillColor(float amount) {
        if (amount >= 1) return 0xFF000000 | AimStyle.PREPARING;
        float t = Math.clamp((amount - 0.8f) * 5, 0, 1);
        return ColorHelper.lerp(t * t * (3 - 2 * t), 0x59FFFFFF, 0xCC000000 | AimStyle.PREPARING);
    }

    private static void interior(DrawContext draw, CombatScene.Style style, float size, float progress) {
        if (style.fill() == null && style.glyph() == Glyph.NONE) return;
        var matrix = draw.getMatrices();
        float side = size - 2;
        matrix.pushMatrix();
        matrix.translate(-side / 2, -side / 2);
        matrix.scale(side / 5, side / 5);
        float amount = style.fill() == null ? 0 : style.fill().amount(progress);
        if (style.glyph() == Glyph.CUTOUT) {
            // 背景沿两条对角线留空，透出原场景。
            int color = fillColor(amount);
            for (int row = 0; row < 5; row++) {
                int x = Math.min(row, 4 - row);
                float top = Math.max(row, 5 * (1 - amount));
                rect(draw, 0, top, x, row + 1, color);
                rect(draw, x + 1, top, 4 - x, row + 1, color);
                rect(draw, 5 - x, top, 5, row + 1, color);
            }
        } else {
            if (amount > 0) rect(draw, 0, 5 * (1 - amount), 5, 5, fillColor(amount));
            if (style.glyph() == Glyph.ALERT) {
                draw.fill(2, 0, 3, 3, 0xFF000000 | style.rgb());
                draw.fill(2, 4, 3, 5, 0xFF000000 | style.rgb());
            } else if (style.glyph() == Glyph.CROSS) {
                for (int i = 0; i < 5; i++) {
                    draw.fill(i, i, i + 1, i + 1, 0xFFFFFFFF);
                    if (i != 2) draw.fill(i, 4 - i, i + 1, 5 - i, 0xFFFFFFFF);
                }
            }
        }
        matrix.popMatrix();
    }

    private static void rect(DrawContext draw, float x, float y, float right, float bottom, int color) {
        if (right <= x || bottom <= y) return;
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(x, y);
        matrix.scale(right - x, bottom - y);
        draw.fill(0, 0, 1, 1, color);
        matrix.popMatrix();
    }

    private static float frameSize(MaceWindow.Timing timing, float progress) {
        return timing.inRange() ? CLOSED : outerSize(timing.opening(progress));
    }

    static List<Shape> bounds(AimProjection.Pixel p, float size, boolean tip, boolean melee,
                              MaceWindow.Timing timing, float progress) {
        float x = p.x(), y = p.y();
        var shapes = new ArrayList<Shape>(10);
        shapes.add(Shape.square(x, y, size));
        if (tip) shapes.add(new Shape(x + 0.5f, y - (melee ? 8.5f : 7.5f), 2.5f, 1.5f, false));
        if (timing != null) cornerBounds(shapes, p, frameSize(timing, progress), timing.inRange());
        return shapes;
    }

    private static int cornerLength(float size) {
        return Math.min(5, (int) (size / 3));
    }

    private static void cornerBounds(List<Shape> shapes, AimProjection.Pixel p, float size, boolean closed) {
        float length = closed ? size / 2 : cornerLength(size);
        for (int i = 0; i < 4; i++) {
            int a = (i & 1) == 0 ? -1 : 1, b = (i & 2) == 0 ? -1 : 1;
            float offset = (size - length) / 2;
            shapes.add(new Shape(p.x() + a * offset, p.y() + b * (size - 1) / 2, length / 2, 0.5f, false));
            shapes.add(new Shape(p.x() + a * (size - 1) / 2, p.y() + b * offset, 0.5f, length / 2, false));
        }
    }

    private static void paint(DrawContext draw, Mark mark, AimProjection.Pixel pixel, float size, int frame,
                              boolean indicator, boolean melee, MaceWindow.Timing timing, float progress) {
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(pixel.x(), pixel.y());
        square(draw, size, 1, frame);
        interior(draw, mark.style(), size, progress);
        if (indicator) {
            int tip = melee ? -7 : -6;
            int color = mark.style().tip();
            draw.fill(-2, tip - 3, 3, tip - 2, color);
            draw.fill(-1, tip - 2, 2, tip - 1, color);
            draw.fill(0, tip - 1, 1, tip, color);
        }
        if (timing != null) {
            if (timing.inRange()) {
                square(draw, CLOSED, 1, signalColor(timing, progress));
            } else {
                int color = timing.warning(progress) ? 0xFFF5F5F5 : 0xDA000000 | mark.style().rgb();
                corners(draw, outerSize(timing.opening(progress)), color);
            }
        }
        matrix.popMatrix();
    }

    private static void vitals(DrawContext draw, AimProjection.Pixel pixel, float size, CombatVitals data) {
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(pixel.x(), pixel.y());
        matrix.translate(-8, size / 2 + 2);
        float scale = 16 / (data.maximum() + data.absorption());
        float health = data.health() * scale;
        float total = health + data.absorption() * scale;
        rect(draw, 0, 0, health, 2, 0xFFDF6469);
        rect(draw, health, 0, total, 2, 0xFFFFCC53);
        rect(draw, total - data.loss() * scale, 0, total, 2, 0xAAFFF3E0);
        matrix.popMatrix();
    }

    static boolean intersectsCursor(AimProjection.Pixel pixel, float size, int width, int height) {
        return Math.abs(pixel.x() - width / 2) <= size / 2 && Math.abs(pixel.y() - height / 2) <= size / 2;
    }

    static boolean inside(AimProjection.Pixel point, int width, int height, int percent) {
        return point != null && Math.abs(2 * point.x() - width) <= width * percent / 100f
                && Math.abs(2 * point.y() - height) <= height * percent / 100f;
    }

    static int opacity(float size, boolean solid) {
        if (solid) return 255;
        float amount = Math.min(1, (size - BASE) / (HOVER - BASE));
        return Math.round(76.5f * (1 + amount));
    }

    static int signalColor(MaceWindow.Timing timing, float progress) {
        if (timing.gliding()) return ColorHelper.lerp(timing.urgency(progress), 0xFF65B6FF, 0xFFFF9B42);
        return timing.shield() ? 0xFFFFD65A : 0xFF60FF87;
    }

    static float outerSize(double opening) {
        return (float) (CLOSED + (32 - CLOSED) * opening);
    }

    static void square(DrawContext draw, float size, float line, int color) {
        float half = size / 2;
        var matrix = draw.getMatrices();
        for (int i = 0; i < 4; i++) {
            matrix.pushMatrix();
            matrix.translate(-half, -half);
            matrix.scale(size - line, line);
            draw.fill(0, 0, 1, 1, color);
            matrix.popMatrix();
            matrix.rotate((float) Math.PI / 2);
        }
    }

    private static void corners(DrawContext draw, float size, int color) {
        var matrix = draw.getMatrices();
        int length = cornerLength(size);
        for (int i = 0; i < 4; i++) {
            matrix.pushMatrix();
            matrix.translate(-size / 2, -size / 2);
            draw.fill(0, 0, length, 1, color);
            draw.fill(0, 1, 1, length, color);
            matrix.popMatrix();
            matrix.rotate((float) Math.PI / 2);
        }
    }
}
