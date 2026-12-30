package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimField;
import com.oneswap.core.AimGuide;
import com.oneswap.core.ArrowAim;
import com.oneswap.core.CombatScene;
import com.oneswap.core.HudView;
import com.oneswap.gui.AimProjection.Pixel;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Locale;

import static com.oneswap.core.AimField.SIZE;

/** 只在同一目标的连续预测之间插值，所有坐标在当前帧重新投影。 */
final class ForecastHud {
    private static final HeatTextures HEAT = new HeatTextures();
    private final AimMotion.Frame frame;
    private final ArrowAim priorTarget;
    private final MinecraftClient mc;
    private final HudView view;
    private final DrawContext draw;
    private final int width, height;

    ForecastHud(MinecraftClient mc, DrawContext draw, AimMotion.Frame frame, AimGuide.Snapshot previous, HudView view) {
        this.view = view;
        this.mc = mc;
        this.draw = draw;
        this.width = draw.getScaledWindowWidth();
        this.height = draw.getScaledWindowHeight();
        this.frame = frame;
        var shot = frame == null ? null : frame.current().shot();
        var prior = previous == null ? null : previous.shot();
        priorTarget = shot != null && shot.tracksFrom(prior) ? prior : null;
    }

    private Pixel pixel(Vec3d direction) {
        return AimProjection.pixel(view, direction, width, height);
    }

    Pixel world(Vec3d position) {
        return pixel(position.subtract(view.origin()));
    }

    boolean blendsPrimary() {
        return priorTarget != null;
    }

    void guides(CombatScene scene, CombatScene old, float progress, OneSwapConfig cfg) {
        if (scene.guides().isEmpty()) return;
        Pixel primary = frame == null ? null : pixel(frame.marker().direction());
        Pixel[] positions = new Pixel[scene.guides().size()];
        for (var entry : scene.guides().entrySet()) {
            var id = entry.getKey();
            var guide = entry.getValue();
            var entity = mc.world.getEntity(id);
            if (entity == null) continue;
            var mark = scene.byId().get(entity.getId());
            if (mark == null || !mark.visible() || !mark.matches(mc, entity)) continue;
            var before = old == null ? null : old.guides().get(id);
            positions[guide.rank()] = pixel(interpolate(before, guide, progress));
        }
        for (var entry : scene.guides().entrySet()) {
            var guide = entry.getValue();
            var p = positions[guide.rank()];
            if (p == null || p.x() < 3 || p.y() < 3 || p.x() > width - 3 || p.y() > height - 3
                    || overlaps(primary, p, cfg.aimWidth / 2f + 4)) continue;
            boolean hidden = false;
            for (int i = 0; i < guide.rank(); i++) {
                if (overlaps(positions[i], p, 7)) {
                    hidden = true;
                    break;
                }
            }
            if (hidden) continue;
            var solution = guide.solution();
            float projected = AimProjection.diameter(view, solution.direction(), solution.radius(), width, height);
            float size = Math.clamp(projected, 4, Math.min(6, cfg.aimWidth));
            int color = AimStyle.color(entry.getKey(), solution, false, old, progress);
            CombatHud.rangedDiamond(draw, p.x(), p.y(), size, 1, color);
        }
    }

    static boolean overlaps(Pixel a, Pixel b, float distance) {
        return a != null && Math.abs(a.x() - b.x()) + Math.abs(a.y() - b.y()) < distance;
    }

    static Vec3d interpolate(CombatScene.Guide old, CombatScene.Guide next, float progress) {
        if (old == null || old.point().squaredDistanceTo(next.point()) >= 4
                || old.solution().direction().dotProduct(next.solution().direction()) < 0.98) return next.solution().direction();
        return old.solution().direction().lerp(next.solution().direction(), progress).normalize();
    }

    void render(OneSwapConfig cfg, float progress) {
        var current = frame.current();
        var previous = frame.previous();
        if (cfg.showAimHeat() && current.heat() != null) {
            var prior = previous == null ? null : previous.heat();
            heat(current.heat(), current.heat().compatible(prior) ? prior : null, cfg.heatOpacity * frame.overlayOpacity());
        }
        ArrowAim shot = current.shot();
        if (shot == null) {
            return;
        }
        ArrowAim old = previous == null ? null : previous.shot();
        if (cfg.targetTrail) {
            path(shot.targetPath(), priorTarget == null ? List.of() : priorTarget.targetPath(), 0x72DDFF, progress);
        }
        Pixel from = pixel(frame.marker().direction());
        for (int i = 0; i < shot.releases().size(); i++) {
            Vec3d before = old != null && i < old.releases().size() ? old.releases().get(i) : null;
            Pixel to = pixel(frame.direction(before, shot.releases().get(i)));
            int alpha = (int) ((235 - i * 32) * (0.5 + 0.5 * shot.solution().confidence()));
            segment(from, to, frame.overlayTint(alpha << 24 | 0xFFDC87), true);
            from = to;
        }
        if (cfg.aimStats) {
            stats(shot);
        }
    }

    private void heat(AimField field, AimField old, float opacity) {
        Vec3d center = frame.direction(old == null ? null : old.axis(), field.axis());
        Vec3d right = frame.direction(old == null ? null : old.rightEdge(), field.rightEdge());
        Vec3d top = frame.direction(old == null ? null : old.topEdge(), field.topEdge());
        Pixel origin = pixel(center), r = pixel(right), u = pixel(top);
        if (origin == null || r == null || u == null) {
            return;
        }
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(origin.x(), origin.y());
        float scale = 2f / (SIZE - 1);
        matrix.mul(new org.joml.Matrix3x2f((r.x() - origin.x()) * scale, (r.y() - origin.y()) * scale,
                (origin.x() - u.x()) * scale, (origin.y() - u.y()) * scale, 0, 0));
        matrix.translate(-SIZE * 0.5F, -SIZE * 0.5F);
        HEAT.draw(mc, draw, field, old, frame.progress(), opacity);
        matrix.popMatrix();
    }

    void area(AimGuide.Area area, int color) {
        var box = area.bounds();
        int alpha = (int) (95 + 150 * area.confidence());
        int tint = alpha << 24 | color & 0xFFFFFF;
        Pixel[] corners = new Pixel[8];
        for (int i = 0; i < (box.getLengthY() == 0 ? 4 : 8); i++) {
            corners[i] = world(new Vec3d((i & 1) == 0 ? box.minX : box.maxX,
                    i < 4 ? box.minY : box.maxY, (i & 2) == 0 ? box.minZ : box.maxZ));
            for (int bit = 1; bit <= 4; bit *= 2) {
                if ((i & bit) != 0) {
                    segment(corners[i - bit], corners[i], tint, false);
                }
            }
        }
        Pixel center = world(box.getCenter());
        if (center != null && Math.hypot(center.x() - width / 2f, center.y() - height / 2f) > 24) {
            var label = Text.translatable("oneswap.hud.forecastTicks", area.ticks());
            draw.drawCenteredTextWithShadow(mc.textRenderer, label, Math.round(center.x()), Math.round(center.y()) - 10, tint);
        }
    }

    void path(List<Vec3d> path, List<Vec3d> old, int rgb, float progress) {
        Pixel previous = null;
        int shared = Math.min(old.size(), path.size());
        boolean continuous = shared > 0 && old.get(shared - 1).squaredDistanceTo(path.get(shared - 1)) < 4;
        for (int i = 0; i < path.size(); i++) {
            Vec3d next = path.get(i);
            if (i == path.size() - 1 && !old.isEmpty() && old.getLast().squaredDistanceTo(next) < 4) {
                next = old.getLast().lerp(next, progress);
            } else if (continuous && i < shared - 1) {
                next = old.get(i).lerp(next, progress);
            }
            Pixel point = world(next);
            int alpha = 205 - 135 * i / path.size();
            segment(previous, point, alpha << 24 | rgb, i == path.size() - 1);
            previous = point;
        }
    }

    void segment(Pixel from, Pixel to, int color, boolean node) {
        if (from == null || to == null) {
            return;
        }
        float dx = to.x() - from.x(), dy = to.y() - from.y();
        float length = (float) Math.hypot(dx, dy);
        if (length < 0.6F) {
            return;
        }
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(from.x(), from.y());
        matrix.rotate((float) Math.atan2(dy, dx));
        float step = Math.max(6, length / 32);
        for (float i = 0; i < length; i += step) {
            matrix.pushMatrix();
            matrix.translate(i, 0);
            matrix.scale(Math.min(length - i, step * 0.5f), 1);
            draw.fill(0, 0, 1, 1, color);
            matrix.popMatrix();
        }
        if (node) {
            matrix.translate(length, 0);
            matrix.rotate((float) Math.PI / 4);
            draw.fill(-1, -1, 2, 2, color);
        }
        matrix.popMatrix();
    }

    private void stats(ArrowAim shot) {
        int cx = width / 2, y = height / 2 + 17;
        int level = (int) Math.ceil(shot.solution().confidence() * 5);
        for (int i = 0; i < 5; i++) {
            int x = cx - 12 + i * 5;
            draw.fill(x, y, x + 4, y + 2, i < level ? 0xFF93EAD9 : 0x90303A47);
        }
        var time = Text.translatable("oneswap.hud.flight", String.format(Locale.ROOT, "%.2f", shot.flight() / 20));
        draw.drawCenteredTextWithShadow(mc.textRenderer, time, cx, y + 4, 0xFFE9F3FE);
    }
}
