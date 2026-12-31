package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimAssist;
import com.oneswap.core.CombatScene;
import com.oneswap.core.CombatVitals;
import com.oneswap.core.CombatScene.Mark;
import com.oneswap.core.MaceWindow;
import com.oneswap.core.TargetLock;
import com.oneswap.gui.HudLayout.Layer;
import com.oneswap.gui.HudLayout.Shape;
import java.util.List;
import java.util.ArrayList;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.Vec3d;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 方框按显示优先级占用屏幕位置。悬停动画不延长触发和就绪状态。 */
final class TargetFrames {
    private static final float BASE = 5;
    private static final float HOVER = 7;
    private static final float MELEE = 9;
    private static final float CLOSED = MELEE + 2;

    private final Map<UUID, Float> animation = new HashMap<>();
    private final Set<UUID> edges = new HashSet<>();
    private final Set<UUID> active = new HashSet<>();
    private final Set<UUID> frameHits = new HashSet<>();
    private final Set<UUID> hitsView = Collections.unmodifiableSet(frameHits);
    private long timestamp;
    private long session = -1;

    Set<UUID> frameHits(CombatScene scene) {
        return scene != null && session == scene.session() ? hitsView : Set.of();
    }

    void reset() {
        animation.clear();
        active.clear();
        frameHits.clear();
        edges.clear();
        timestamp = 0;
    }

    void draw(MinecraftClient mc, DrawContext draw, ForecastHud hud, CombatScene scene, CombatScene old,
              float progress, long now, OneSwapConfig cfg) {
        if (session != scene.session()) {
            reset();
            session = scene.session();
        }
        float step = timestamp == 0 ? 0 : Math.clamp((now - timestamp) / 70_000_000f, 0f, 1f);
        timestamp = now;
        edges.retainAll(scene.locks());
        active.clear();
        frameHits.clear();
        var assist = AimAssist.active(mc, cfg) ? scene.assist() : null;
        boolean smash = assist != null && assist.mode() == AimAssist.Mode.SMASH;
        for (Mark mark : scene.marks()) {
            var entity = mc.world.getEntityById(mark.id());
            if (!mark.shown(cfg) || !mark.matches(mc, entity)) continue;
            var box = entity.getBoundingBox();
            Vec3d center = box.getCenter().add(entity.getLerpedPos(progress).subtract(entity.getEntityPos()));
            Mark prior = old == null ? null : old.byId().get(mark.id());
            if (prior != null && !prior.uuid().equals(mark.uuid())) prior = null;
            if (mark.primary() && !hud.blendsPrimary()) prior = null;
            boolean assisted = assist != null && assist.matches(mark.id(), mark.uuid());
            Vec3d point = !assisted && cfg.targetTrail && cfg.arrowGuide ? prediction(mark, prior, progress) : null;
            boolean locked = mark.visible() && scene.locks().contains(mark.uuid()) && TargetLock.contains(mark.uuid());
            int width = draw.getScaledWindowWidth(), height = draw.getScaledWindowHeight();
            var current = hud.world(center);
            if (locked && !inside(current, width, height, 100)) {
                var edge = AimProjection.project(hud.view, center.subtract(hud.view.origin()), width, height);
                if (edge != null && edge.edge() && outside(current, width, height, edges.contains(mark.uuid()))) {
                    edges.add(mark.uuid());
                    var x = edge.x();
                    var y = edge.y();
                    double bearing = Math.atan2(y - height / 2, x - width / 2);
                    hud.layout.add(mark.uuid(), assisted ? Layer.ASSIST : Layer.LOCK, mark.red() ? 0 : 1,
                            List.of(Shape.square(x, y, 17)),
                            () -> CombatHud.chevron(draw, x, y, bearing, 0xFF000000 | mark.rgb()));
                }
                continue;
            }
            edges.remove(mark.uuid());
            var prediction = point == null ? null : hud.world(point);
            boolean projected = point != null && (!locked || inside(prediction, width, height, 100));
            var pixel = projected ? prediction : current;
            int range = assisted || locked || mark.primary() || mark.hover() || mark.timing() != null ? 100 : cfg.markerView;
            if (!inside(pixel, width, height, range)) continue;
            var timing = mark.timing();
            boolean enlarged = assisted || locked || mark.hover() || mark.recent();
            boolean melee = timing != null || assisted && smash;
            float size = innerSize(animation.getOrDefault(mark.uuid(), BASE), enlarged, melee, step);
            if (mark.visible() && intersectsCursor(pixel, size, draw.getScaledWindowWidth(), draw.getScaledWindowHeight())) {
                frameHits.add(mark.uuid());
            }
            if (size > BASE) {
                active.add(mark.uuid());
                animation.put(mark.uuid(), size);
            }
            var layer = priority(mark, assisted, locked);
            double order = timing != null && Double.isFinite(timing.enter()) ? timing.enter() : 0;
            var vitals = scene.vitals().get(mark.uuid());
            var visibleTiming = smash && !cfg.divePreview ? null : timing;
            var shapes = bounds(pixel, size, locked || assisted, melee, visibleTiming, progress);
            boolean flash = vitals != null && vitals.lethal() && scene.tick() < vitals.flashUntil();
            if (vitals != null && vitals.maximum() > 0) {
                shapes.add(new Shape(pixel.x(), pixel.y() + size / 2 + 3, 8, 1, false));
                if (flash) cornerBounds(shapes, pixel, size + 4, false, false);
            }
            hud.layout.add(mark.uuid(), layer, order, shapes, () -> {
                if (projected && !mark.primary() && scene.lines()) hud.segment(current, pixel, 0x9972DDFF, false);
                paint(draw, mark, pixel, size, assisted, locked, melee, visibleTiming, progress);
                if (vitals != null) vitals(draw, pixel, size, vitals, flash);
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
        var timing = mark.timing();
        if (timing != null && (timing.actual() || timing.enter() <= timing.lead() + 1)) return Layer.IMMINENT;
        if (locked) return Layer.LOCK;
        if (mark.primary() || timing != null && Double.isFinite(timing.enter())) return Layer.PRIMARY;
        if (mark.hover() || mark.recent()) return Layer.HOVER;
        return mark.red() ? Layer.RED : Layer.NORMAL;
    }

    static List<Shape> bounds(AimProjection.Pixel p, float size, boolean tip, boolean melee,
                              MaceWindow.Timing timing, float progress) {
        float x = p.x(), y = p.y();
        var shapes = new ArrayList<Shape>(10);
        shapes.add(Shape.square(x, y, size));
        if (tip) shapes.add(new Shape(x + 0.5f, y - (melee ? 8.5f : 7.5f), 2.5f, 1.5f, false));
        if (timing != null) {
            boolean closed = timing.signal(progress);
            cornerBounds(shapes, p, closed ? CLOSED : outerSize(timing.opening(progress)), closed,
                    !Double.isFinite(timing.enter()));
        }
        return shapes;
    }

    private static int cornerLength(float size) {
        return Math.min(5, (int) (size / 3));
    }

    static void cornerBounds(List<Shape> shapes, AimProjection.Pixel p, float size, boolean closed, boolean dashed) {
        float length = closed ? size / 2 : cornerLength(size);
        for (int i = 0; i < 4; i++) {
            int a = (i & 1) == 0 ? -1 : 1, b = (i & 2) == 0 ? -1 : 1;
            for (float start = 0; start < length; start += dashed ? 3 : length) {
                float span = dashed ? Math.min(2, length - start) : length;
                float offset = (size - span) / 2 - start;
                shapes.add(new Shape(p.x() + a * offset, p.y() + b * (size - 1) / 2, span / 2, 0.5f, false));
                shapes.add(new Shape(p.x() + a * (size - 1) / 2, p.y() + b * offset, 0.5f, span / 2, false));
            }
        }
    }

    private static void paint(DrawContext draw, Mark mark, AimProjection.Pixel pixel, float size, boolean assisted,
                              boolean locked, boolean melee, MaceWindow.Timing timing, float progress) {
        int alpha = opacity(size, mark.red() || locked);
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(pixel.x(), pixel.y());
        square(draw, size, 1, alpha << 24 | mark.rgb());
        if (assisted || locked) {
            int tip = melee ? -7 : -6;
            int color = indicatorColor(mark.rgb(), assisted);
            draw.fill(-2, tip - 3, 3, tip - 2, color);
            draw.fill(-1, tip - 2, 2, tip - 1, color);
            draw.fill(0, tip - 1, 1, tip, color);
        }
        if (timing != null) {
            if (timing.signal(progress)) {
                square(draw, CLOSED, 1, signalColor(timing));
            } else {
                boolean dashed = !Double.isFinite(timing.enter());
                int tint = dashed ? 0x66000000 : 0xDA000000;
                corners(draw, outerSize(timing.opening(progress)), tint | mark.rgb(), dashed);
            }
        }
        matrix.popMatrix();
    }

    private static void vitals(DrawContext draw, AimProjection.Pixel pixel, float size, CombatVitals data, boolean flash) {
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(pixel.x(), pixel.y());
        if (data.cooldown() < 1) {
            float extent = size - 2;
            for (int sign = -1; sign <= 1; sign += 2) {
                matrix.pushMatrix();
                matrix.translate(sign * (size / 2 - 0.5f) - 0.5f, -extent / 2);
                matrix.scale(1, extent * (1 - data.cooldown()));
                draw.fill(0, 0, 1, 1, 0xD0181A22);
                matrix.popMatrix();
            }
        }
        if (data.maximum() > 0) {
            if (flash) corners(draw, size + 4, 0xFFFCD592, false);
            matrix.translate(-8, size / 2 + 2);
            float scale = 16 / (data.maximum() + data.absorption());
            float health = data.health() * scale;
            float total = health + data.absorption() * scale;
            bar(draw, 0, health, 0xFFDF6469);
            bar(draw, health, total, 0xFFFFCC53);
            bar(draw, total - data.loss() * scale, total, 0xAAFFF3E0);
        }
        matrix.popMatrix();
    }

    private static void bar(DrawContext draw, float start, float end, int tint) {
        if (end <= start) return;
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(start, 0);
        matrix.scale(end - start, 2);
        draw.fill(0, 0, 1, 1, tint);
        matrix.popMatrix();
    }

    static int indicatorColor(int identity, boolean assisted) {
        return assisted ? 0xFF60FF87 : 0xFF000000 | identity;
    }

    static boolean intersectsCursor(AimProjection.Pixel pixel, float size, int width, int height) {
        return Math.abs(pixel.x() - width / 2) <= size / 2 && Math.abs(pixel.y() - height / 2) <= size / 2;
    }

    static boolean inside(AimProjection.Pixel point, int width, int height, int percent) {
        return point != null && Math.abs(2 * point.x() - width) <= width * percent / 100f
                && Math.abs(2 * point.y() - height) <= height * percent / 100f;
    }

    static Vec3d prediction(Mark mark, Mark prior, float progress) {
        if (mark.timing() != null) return null;
        Vec3d point = mark.predicted();
        if (point == null || prior == null || prior.primary() != mark.primary() || prior.predicted() == null
                || !prior.uuid().equals(mark.uuid()) || prior.predicted().squaredDistanceTo(point) >= 4) return point;
        return prior.predicted().lerp(point, progress);
    }

    static float innerSize(float prior, boolean triggered, boolean melee, float step) {
        if (melee) return MELEE;
        float target = triggered ? HOVER : BASE;
        float delta = (prior > HOVER ? MELEE - target : HOVER - BASE) * step;
        return Math.clamp(target, prior - delta, prior + delta);
    }

    static int opacity(float size, boolean solid) {
        if (solid) return 255;
        float amount = Math.min(1, (size - BASE) / (HOVER - BASE));
        return Math.round(76.5f * (1 + amount));
    }

    static int signalColor(MaceWindow.Timing timing) {
        if (timing.gliding()) return 0xFF85D5FF;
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

    private static void corners(DrawContext draw, float size, int color, boolean dashed) {
        var matrix = draw.getMatrices();
        int length = cornerLength(size);
        for (int i = 0; i < 4; i++) {
            matrix.pushMatrix();
            matrix.translate(-size / 2, -size / 2);
            for (int start = 0; start < length; start += dashed ? 3 : length) {
                int end = dashed ? Math.min(start + 2, length) : length;
                draw.fill(start, 0, end, 1, color);
                draw.fill(0, Math.max(1, start), 1, end, color);
            }
            matrix.popMatrix();
            matrix.rotate((float) Math.PI / 2);
        }
    }
}
