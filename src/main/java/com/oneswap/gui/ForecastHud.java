package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimField;
import com.oneswap.core.AimGuide;
import com.oneswap.core.ArrowAim;
import com.oneswap.core.CombatScene;
import com.oneswap.core.HudView;
import com.oneswap.core.AirLanding;
import com.oneswap.core.ProjectileForecast;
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
    final HudLayout layout;
    final HudView view;
    private final DrawContext draw;
    private final WorldMarkers markers;
    private final int width, height;

    ForecastHud(MinecraftClient mc, DrawContext draw, AimMotion.Frame frame, AimGuide.Snapshot previous, HudView view, HudLayout layout) {
        this.layout = layout;
        this.view = view;
        this.mc = mc;
        this.draw = draw;
        this.width = draw.getScaledWindowWidth();
        this.height = draw.getScaledWindowHeight();
        this.frame = frame;
        markers = new WorldMarkers(draw, view.origin(), this::world);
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
        for (var entry : scene.guides().entrySet()) {
            var id = entry.getKey();
            var guide = entry.getValue();
            var entity = mc.world.getEntity(id);
            if (entity == null) continue;
            var mark = scene.byId().get(entity.getId());
            if (mark == null || !mark.visible() || !mark.matches(mc, entity)) continue;
            var before = old == null ? null : old.guides().get(id);
            var axis = interpolate(before, guide, progress);
            var p = pixel(axis);
            if (p == null || p.x() < 3 || p.y() < 3 || p.x() > width - 3 || p.y() > height - 3) continue;
            var solution = guide.solution();
            float projected = AimProjection.diameter(view, axis, solution.radius(), width, height);
            float size = Math.clamp(projected, 4, Math.min(6, cfg.aimWidth));
            int color = AimStyle.color(entry.getKey(), solution, false, old, progress);
            layout.add(id, HudLayout.Layer.GUIDE, guide.rank(), List.of(HudLayout.Shape.diamond(p.x(), p.y(), size)),
                    () -> CombatHud.rangedDiamond(draw, p.x(), p.y(), size, cfg.aimThickness, color));
        }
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
            path(shot.targetPath(), priorTarget == null ? List.of() : priorTarget.targetPath(), 0x72DDFF, progress, Trail.NORMAL);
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

    void landing(AirLanding landing, float progress) {
        markers.landing(landing, progress);
    }

    void projectiles(CombatScene scene, CombatScene old, float progress, OneSwapConfig cfg) {
        if (cfg.incomingAim) {
            for (var aim : scene.aims().values()) {
                if (!aim.matches(mc)) continue;
                var previous = old == null ? null : old.aims().get(aim.uuid());
                path(aim.path(), aim.continues(previous) ? previous.path() : List.of(), 0xFFB766, progress,
                        aim.intersects() ? Trail.AIMED : Trail.POSSIBLE);
            }
        }
        for (var p : scene.projectiles().values()) {
            if (p.id() >= 0) {
                var e = mc.world.getEntityById(p.id());
                if (e == null || e.isRemoved() || !p.uuid().equals(e.getUuid())) continue;
            }
            boolean pearl = p.kind() == ProjectileForecast.Kind.PEARL;
            boolean warn = p.danger() && cfg.dangerWarning;
            boolean whole = pearl ? cfg.pearlLanding : cfg.incomingPaths;
            if (!whole && !warn) continue;
            var previous = old == null ? null : old.projectiles().get(p.uuid());
            if (previous != null && (previous.id() != p.id() || previous.kind() != p.kind()
                    || previous.direction().dotProduct(p.direction()) < 0.9)) previous = null;
            if (pearl) {
                markers.pearl(p, previous, progress);
                continue;
            }
            int color = p.source() == ProjectileForecast.Source.HOSTILE ? 0xFFA568 : 0xB6B9C2;
            if (whole) {
                path(p.path(), previous == null ? List.of() : previous.path(), color, progress, Trail.NORMAL);
                if (p.showsImpact()) collision(p, color);
            }
            if (!warn) continue;
            int danger = p.risk() == ProjectileForecast.Risk.BLAST ? 0xFFBE48 : 0xFF594E;
            Vec3d origin = previous == null || previous.origin().squaredDistanceTo(p.origin()) > 16
                    ? p.origin() : previous.origin().lerp(p.origin(), progress);
            var source = AimProjection.project(view, origin.subtract(view.origin()), width, height);
            if (source != null) warning(p, source, danger, progress);
        }
    }

    private void collision(ProjectileForecast.Prediction p, int tint) {
        var pixel = world(p.impact());
        if (!TargetFrames.inside(pixel, width, height, 100)) return;
        layout.add(p.uuid(), HudLayout.Layer.IMPACT, p.time(),
                List.of(HudLayout.Shape.square(pixel.x(), pixel.y(), 7)), () -> {
                    var matrix = draw.getMatrices();
                    matrix.pushMatrix();
                    matrix.translate(pixel.x(), pixel.y());
                    matrix.rotate((float) Math.PI / 4);
                    draw.fill(-3, 0, 4, 1, 0xE0000000 | tint);
                    draw.fill(0, -3, 1, 4, 0xE0000000 | tint);
                    matrix.popMatrix();
                });
    }

    private void warning(ProjectileForecast.Prediction p, AimProjection source, int tint, float progress) {
        int length = (int) Math.clamp(11 - p.time() / 2, 4, 11);
        if (!source.edge()) {
            int radius = 2 + length / 3;
            layout.add(p.uuid(), HudLayout.Layer.WARNING, p.time(),
                    List.of(HudLayout.Shape.square(source.x(), source.y(), 2 * radius + 2)), () -> {
                        var nodes = p.path();
                        path(nodes.subList(Math.max(0, nodes.size() - 4), nodes.size()), List.of(), tint, progress, Trail.NORMAL);
                        var matrix = draw.getMatrices();
                        matrix.pushMatrix();
                        matrix.translate(source.x(), source.y());
                        draw.fill(-radius, -2, 1 - radius, 3, 0xEF000000 | tint);
                        draw.fill(radius - 1, -2, radius, 3, 0xEF000000 | tint);
                        matrix.popMatrix();
                    });
            return;
        }
        double angle = Math.atan2(source.y() - height / 2, source.x() - width / 2);
        float radius = Math.min(width, height) * 0.32f;
        float x = width / 2f + radius * (float) Math.cos(angle);
        float y = height / 2f + radius * (float) Math.sin(angle);
        layout.add(p.uuid(), HudLayout.Layer.WARNING, p.time(),
                List.of(HudLayout.Shape.square(x, y, 22)), () -> {
                    var matrix = draw.getMatrices();
                    matrix.pushMatrix();
                    matrix.translate(x, y);
                    matrix.rotate((float) angle);
                    draw.fill(-1, -length, 1, length, 0xEF000000 | tint);
                    matrix.popMatrix();
                });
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

    enum Trail {
        NORMAL(205, 70, true), POSSIBLE(105, 42, false), AIMED(195, 125, false);

        final int start;
        final int end;
        final boolean node;

        Trail(int start, int end, boolean node) {
            this.start = start;
            this.end = end;
            this.node = node;
        }
    }

    void path(List<Vec3d> path, List<Vec3d> old, int rgb, float progress, Trail style) {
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
            int alpha = style.start + (style.end - style.start) * i / path.size();
            segment(previous, point, alpha << 24 | rgb, style.node && i == path.size() - 1);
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
