package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.CombatScene;
import com.oneswap.core.CombatScene.Mark;
import com.oneswap.core.MaceWindow;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 方框按显示优先级占用屏幕位置。悬停动画不延长触发和就绪状态。 */
final class TargetFrames {
    private final Map<UUID, Float> animation = new HashMap<>();
    private final LongOpenHashSet occupied = new LongOpenHashSet();
    private final Set<UUID> active = new HashSet<>();
    private long timestamp;
    private long session = -1;

    void reset() {
        animation.clear();
        active.clear();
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
        for (Mark mark : scene.marks()) {
            var entity = mc.world.getEntityById(mark.id());
            if (!mark.shown(cfg) || !mark.matches(mc, entity)) continue;
            var box = entity.getBoundingBox();
            Vec3d center = box.getCenter().add(entity.getLerpedPos(progress).subtract(entity.getEntityPos()));
            Mark prior = old == null ? null : old.byId().get(mark.id());
            if (prior != null && !prior.uuid().equals(mark.uuid())) prior = null;
            if (mark.primary() && !hud.blendsPrimary()) prior = null;
            Vec3d point = cfg.targetTrail && cfg.arrowGuide ? prediction(mark, prior, progress) : null;
            var pixel = hud.world(point == null ? center : point);
            boolean locked = mark.visible() && mark.uuid().equals(scene.lock());
            int range = locked || mark.primary() || mark.hover() ? 100 : cfg.markerView;
            if (!inside(pixel, draw.getScaledWindowWidth(), draw.getScaledWindowHeight(), range) || !occupy(pixel)) continue;
            if (point != null && !mark.primary() && scene.lines()) {
                hud.segment(hud.world(center), pixel, 0x9972DDFF, false);
            }
            boolean enlarged = locked || mark.hover() || mark.recent();
            float amount = Math.clamp(animation.getOrDefault(mark.uuid(), 0f) + (enlarged ? step : -step), 0f, 1f);
            if (amount > 0) {
                active.add(mark.uuid());
                animation.put(mark.uuid(), amount);
            }
            float size = 5 + 2 * amount;
            int alpha = mark.red() || locked ? 255 : Math.round(76.5f * (1 + amount));
            var matrix = draw.getMatrices();
            matrix.pushMatrix();
            matrix.translate(pixel.x(), pixel.y());
            square(draw, size, 1, alpha << 24 | mark.rgb());
            if (locked) {
                draw.fill(-2, -9, 3, -8, 0xFF000000 | mark.rgb());
                draw.fill(-1, -8, 2, -7, 0xFF000000 | mark.rgb());
                draw.fill(0, -7, 1, -6, 0xFF000000 | mark.rgb());
            }
            if (cfg.maceGuide && mark.arrival() != null) {
                double t = mark.arrival();
                if (prior != null && prior.arrival() != null && Double.isFinite(prior.arrival())
                        && Double.isFinite(t) && t > 0) {
                    t = prior.arrival() + (t - prior.arrival()) * progress;
                }
                int color = mark.timing() == MaceWindow.Cue.READY ? 0xFF60FF87
                        : mark.timing() == MaceWindow.Cue.SHIELD ? 0xFFFFD65A
                        : (Double.isFinite(t) ? 0xDA000000 : 0x66000000) | mark.rgb();
                corners(draw, outerSize(size, t), color);
            }
            matrix.popMatrix();
        }
        animation.keySet().retainAll(active);
    }

    static boolean inside(AimProjection.Pixel point, int width, int height, int percent) {
        return point != null && Math.abs(2 * point.x() - width) <= width * percent / 100f
                && Math.abs(2 * point.y() - height) <= height * percent / 100f;
    }

    static Vec3d prediction(Mark mark, Mark prior, float progress) {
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

    static float outerSize(float inner, double ticks) {
        double value = ticks >= 10 ? 32 : ticks >= 6 ? 24 + (ticks - 6) * 2
                : ticks >= 3 ? 17 + (ticks - 3) * 7 / 3 : ticks >= 1 ? 11 + (ticks - 1) * 3
                : inner + 4 + (7 - inner) * ticks;
        return (float) Math.max(inner + 4, value);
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
