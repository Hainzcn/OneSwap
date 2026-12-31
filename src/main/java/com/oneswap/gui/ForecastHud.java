package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimField;
import com.oneswap.core.AimGuide;
import com.oneswap.core.ArrowAim;
import com.oneswap.core.CombatScene;
import com.oneswap.core.HudView;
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
    private final MinecraftClient mc;
    final HudLayout layout;
    private final HudView view;
    private final CombatFrame sample;
    private final DrawContext draw;
    private final int width, height;

    ForecastHud(MinecraftClient mc, DrawContext draw, CombatFrame sample, HudView view, HudLayout layout) {
        this.layout = layout;
        this.view = view;
        this.mc = mc;
        this.draw = draw;
        this.width = draw.getScaledWindowWidth();
        this.height = draw.getScaledWindowHeight();
        this.sample = sample;
        this.frame = sample.aim();
    }

    private Pixel pixel(Vec3d direction) {
        return AimProjection.pixel(view, direction, width, height);
    }

    Pixel world(Vec3d position) {
        return AimProjection.pixel(sample.world().project(position), width, height);
    }

    AimProjection bearing(Vec3d position) {
        return AimProjection.project(sample.world().project(position), width, height);
    }

    void guides(OneSwapConfig cfg) {
        var scene = sample.scene();
        if (scene.guides().isEmpty()) return;
        var old = sample.old();
        float progress = sample.progress();
        for (var target : sample.targets()) {
            var id = target.mark().uuid();
            var guide = scene.guides().get(id);
            if (guide == null || !target.mark().visible()) continue;
            var before = old == null ? null : old.guides().get(id);
            var axis = interpolate(before, guide, progress);
            var p = pixel(axis);
            if (p == null || p.x() < 3 || p.y() < 3 || p.x() > width - 3 || p.y() > height - 3) continue;
            var solution = guide.solution();
            float projected = AimProjection.diameter(view, axis, solution.radius(), width, height);
            float size = Math.clamp(projected, 4, Math.min(6, cfg.aimWidth));
            int color = AimStyle.color(id, solution, false, old, progress);
            layout.add(id, HudLayout.Layer.GUIDE, guide.rank(), List.of(HudLayout.Shape.diamond(p.x(), p.y(), size)),
                    () -> CombatHud.rangedDiamond(draw, p.x(), p.y(), size, cfg.aimThickness, color));
        }
    }

    static Vec3d interpolate(CombatScene.Guide old, CombatScene.Guide next, float progress) {
        if (old == null || old.point().squaredDistanceTo(next.point()) >= 4
                || old.solution().direction().dotProduct(next.solution().direction()) < 0.98) return next.solution().direction();
        return old.solution().direction().lerp(next.solution().direction(), progress).normalize();
    }

    void render(OneSwapConfig cfg) {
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
        float phase = 0;
        Pixel from = pixel(frame.marker().direction());
        for (int i = 0; i < shot.releases().size(); i++) {
            Vec3d before = old != null && i < old.releases().size() ? old.releases().get(i) : null;
            Pixel to = pixel(frame.direction(before, shot.releases().get(i)));
            int alpha = (int) ((235 - i * 32) * (0.5 + 0.5 * shot.solution().confidence()));
            phase = release(from, to, frame.overlayTint(alpha << 24 | 0xFFDC87), phase);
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

    void warnings() {
        int rank = 0;
        for (var p : sample.projectiles()) {
            if (!p.warn()) continue;
            var source = bearing(p.position());
            if (source != null && sample.arcs().warning(source.edge(), p.shot().uuid())) {
                warning(p.shot(), source, AimStyle.danger(p.shot().risk()), rank++);
            }
        }
    }

    private void warning(ProjectileForecast.Prediction p, AimProjection source, int tint, int rank) {
        double remaining = p.time() - sample.progress();
        int length = (int) Math.clamp(11 - remaining / 2, 4, 11);
        if (!source.edge()) {
            int radius = 2 + length / 3;
            layout.add(p.uuid(), HudLayout.Layer.WARNING, rank,
                    List.of(HudLayout.Shape.square(source.x(), source.y(), 2 * radius + 2)), () -> {
                        var matrix = draw.getMatrices();
                        matrix.pushMatrix();
                        matrix.translate(source.x(), source.y());
                        draw.fill(-radius, -2, 1 - radius, 3, tint);
                        draw.fill(radius - 1, -2, radius, 3, tint);
                        matrix.popMatrix();
                    });
            return;
        }
        double angle = view.bearing(p.direction());
        float radius = Math.min(width, height) * 0.32f;
        float x = width / 2f + radius * (float) Math.cos(angle);
        float y = height / 2f + radius * (float) Math.sin(angle);
        layout.add(p.uuid(), HudLayout.Layer.WARNING, rank,
                List.of(HudLayout.Shape.square(x, y, 22)), () -> {
                    var matrix = draw.getMatrices();
                    matrix.pushMatrix();
                    matrix.translate(x, y);
                    matrix.rotate((float) angle);
                    draw.fill(-1, -length, 1, length, tint);
                    matrix.popMatrix();
                });
    }

    void area(AimGuide.Area area, int color) {
        int tint = AimStyle.area(area, color);
        Pixel center = world(area.bounds().getCenter());
        if (center != null && Math.hypot(center.x() - width / 2f, center.y() - height / 2f) > 24) {
            var label = Text.translatable("oneswap.hud.forecastTicks", area.ticks());
            draw.drawCenteredTextWithShadow(mc.textRenderer, label, Math.round(center.x()), Math.round(center.y()) - 10, tint);
        }
    }

    private float release(Pixel from, Pixel to, int color, float phase) {
        if (from == null || to == null) return 0;
        float dx = to.x() - from.x(), dy = to.y() - from.y();
        float length = (float) Math.hypot(dx, dy);
        if (length < 0.001F) return phase;
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(from.x(), from.y());
        matrix.rotate((float) Math.atan2(dy, dx));
        for (float at = -phase; at < length; at += 6) {
            float start = Math.max(0, at), end = Math.min(length, at + 3);
            if (end <= start) continue;
            matrix.pushMatrix();
            matrix.translate(start, 0);
            matrix.scale(end - start, 1);
            draw.fill(0, 0, 1, 1, color);
            matrix.popMatrix();
        }
        matrix.translate(length, 0);
        matrix.rotate((float) Math.PI / 4);
        draw.fill(-1, -1, 2, 2, color);
        matrix.popMatrix();
        return (phase + length) % 6;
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
