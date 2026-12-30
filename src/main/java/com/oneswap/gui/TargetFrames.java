package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimAssist;
import com.oneswap.core.CombatScene;
import com.oneswap.core.CombatScene.Mark;
import com.oneswap.core.MaceWindow;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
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
    private final LongOpenHashSet occupied = new LongOpenHashSet();
    private final Set<UUID> active = new HashSet<>();
    private final Set<UUID> frameHits = new HashSet<>();
    private final Set<UUID> hitsView = Collections.unmodifiableSet(frameHits);
    private long timestamp;
    private long session = -1;

    Set<UUID> frameHits() {
        return hitsView;
    }

    void reset() {
        animation.clear();
        active.clear();
        frameHits.clear();
        occupied.clear();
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
        occupied.clear();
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
            var pixel = hud.world(point == null ? center : point);
            boolean locked = mark.visible() && scene.locks().contains(mark.uuid());
            int range = assisted || locked || mark.primary() || mark.hover() || mark.timing() != null ? 100 : cfg.markerView;
            if (!inside(pixel, draw.getScaledWindowWidth(), draw.getScaledWindowHeight(), range)) continue;
            var timing = mark.timing();
            boolean enlarged = assisted || locked || mark.hover() || mark.recent();
            boolean melee = timing != null || assisted && smash;
            float size = innerSize(animation.getOrDefault(mark.uuid(), BASE), enlarged, melee, step);
            if (mark.visible() && intersectsCursor(pixel, size, draw.getScaledWindowWidth(), draw.getScaledWindowHeight())) {
                frameHits.add(mark.uuid());
            }
            if (!occupy(pixel)) continue;
            if (point != null && !mark.primary() && scene.lines()) {
                hud.segment(hud.world(center), pixel, 0x9972DDFF, false);
            }
            if (size > BASE) {
                active.add(mark.uuid());
                animation.put(mark.uuid(), size);
            }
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
            if (timing != null && !smash) {
                if (timing.signal(progress)) {
                    square(draw, CLOSED, 1, signalColor(timing));
                } else {
                    int tint = Double.isFinite(timing.enter()) ? 0xDA000000 : 0x66000000;
                    corners(draw, outerSize(timing.opening(progress)), tint | mark.rgb());
                }
            }
            matrix.popMatrix();
        }
        animation.keySet().retainAll(active);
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

    private boolean occupy(AimProjection.Pixel p) {
        int x = (int) (p.x() / 3), y = (int) (p.y() / 3);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                if (occupied.contains((long) (x + dx) << 32 | (y + dy) & 0xffffffffL)) return false;
            }
        }
        occupied.add((long) x << 32 | y & 0xffffffffL);
        return true;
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

    private static void corners(DrawContext draw, float size, int color) {
        var matrix = draw.getMatrices();
        int length = Math.min(5, (int) (size / 3));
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
