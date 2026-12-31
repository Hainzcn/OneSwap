package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimGuide;
import com.oneswap.core.CombatScene;
import com.oneswap.core.HudView;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** HUD 只消费 tick 生成的状态，按原版缩放后的窗口坐标绘制。 */
public final class CombatHud {
    private static final TargetFrames TARGETS = new TargetFrames();
    private static final HudLayout LAYOUT = new HudLayout();
    private static final AimMotion MOTION = new AimMotion();
    private static final int GOLD = 0xFFFFD478;
    private static final int VIOLET = 0xFFD6ACFF;
    private static final int BLUE = 0xFF85D5FF;
    private static final int INK = 0xC0101520;

    private CombatHud() {
    }

    public static Set<UUID> frameHits() {
        return TARGETS.frameHits(AimGuide.current());
    }

    public static void reset() {
        MOTION.reset();
        TARGETS.reset();
        LAYOUT.reset();
    }

    public static void render(DrawContext draw, RenderTickCounter tick) {
        var mc = MinecraftClient.getInstance();
        var cfg = OneSwapConfig.get();
        var scene = AimGuide.current();
        if (scene == null || !CombatScene.active(mc)) {
            reset();
            return;
        }
        long now = System.nanoTime();
        float t = tick.getTickProgress(false);
        var old = AimGuide.previous();
        var prompt = scene.prompt();
        if (prompt != null && prompt.shot() != null) {
            var shot = prompt.shot();
            var target = scene.byId().get(shot.entityId());
            if (!cfg.arrowGuide || target == null || !target.matches(mc, mc.world.getEntityById(shot.entityId()))) {
                prompt = null;
            }
        }
        var previous = old == null ? null : old.prompt();
        var frame = MOTION.sample(prompt, prompt != null && prompt.blendsFrom(previous) ? previous : null,
                t, cfg.aimSmoothing, now);
        var view = HudView.capture(mc.gameRenderer);
        if (old == null || old.session() != scene.session()) LAYOUT.reset();
        ForecastHud forecast = new ForecastHud(mc, draw, frame, previous, view, LAYOUT);
        int color = frame == null ? 0 : aimColor(frame, old, t);
        if (frame != null) {
            forecast.render(cfg, t);
            if (frame.area() != null) forecast.area(frame.area(), color);
        }
        if (cfg.arrowGuide && !scene.path().isEmpty()) {
            boolean continuous = old != null && Objects.equals(scene.assist(), old.assist());
            forecast.path(scene.path(), continuous ? old.path() : List.of(), 0xFFE9B4, t, ForecastHud.Trail.NORMAL);
        }
        if (scene.landing() != null) forecast.landing(scene.landing(), t);
        forecast.projectiles(scene, old, t, cfg);
        TARGETS.draw(mc, draw, forecast, scene, old, t, now, cfg);
        if (cfg.arrowGuide && cfg.secondaryCount > 0) forecast.guides(scene, old, t, cfg);
        if (frame != null) aim(draw, frame, cfg, now, color, view);
        LAYOUT.render();
        AimGuide.recordFrame(System.nanoTime() - now);
    }

    private static int aimColor(AimMotion.Frame frame, CombatScene old, float progress) {
        var shot = frame.current().shot();
        return switch (frame.marker().kind()) {
            case PEARL -> VIOLET;
            case COUNTDOWN -> GOLD;
            case ARROW -> AimStyle.color(shot.target(), shot.solution(), true, old, progress);
            case CHARGE, WATER -> BLUE;
            case WIND -> 0xFF65E4CF;
            case SNOW -> 0xFFFFFFFF;
        };
    }

    private static void aim(DrawContext draw, AimMotion.Frame frame, OneSwapConfig cfg, long now, int color, HudView view) {
        var marker = frame.marker();
        int width = draw.getScaledWindowWidth();
        int height = draw.getScaledWindowHeight();
        var point = AimProjection.project(view, marker.direction(), width, height);
        if (point == null || point.edge()) return;
        float x = point.x();
        float y = point.y();
        if (marker.kind() == AimGuide.Kind.ARROW || marker.intercept() != null) {
            double radius = marker.intercept() == null ? frame.current().shot().solution().radius()
                    : marker.intercept().tolerance();
            float bound = AimProjection.diameter(view, marker.direction(), radius, width, height);
            float size = MOTION.diameter(Math.clamp(bound, 4, cfg.aimWidth), now);
            var shot = frame.current().shot();
            LAYOUT.add(shot == null ? null : shot.target(), HudLayout.Layer.AIM, 0,
                    List.of(HudLayout.Shape.diamond(x, y, size)),
                    () -> rangedDiamond(draw, x, y, size, cfg.aimThickness, color));
        } else {
            LAYOUT.add(null, HudLayout.Layer.AIM, 0, List.of(HudLayout.Shape.diamond(x, y, 14)),
                    () -> diamond(draw, x, y, color, INK));
        }
    }

    static void rangedDiamond(DrawContext draw, float x, float y, float size, int line, int tint) {
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(x, y);
        matrix.rotate((float) Math.PI / 4);
        float side = size * 0.70710678f;
        TargetFrames.square(draw, side, Math.min(line, (side - 0.8f) / 2), tint);
        matrix.popMatrix();
    }

    private static void diamond(DrawContext draw, float x, float y, int color, int ink) {
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(x, y);
        matrix.rotate((float) Math.PI / 4);
        for (int i = 0; i < 4; i++) {
            draw.fill(-5, -5, 5, -2, ink);
            draw.fill(-4, -4, 4, -3, color);
            matrix.rotate((float) Math.PI / 2);
        }
        matrix.popMatrix();
    }

    static void chevron(DrawContext draw, float x, float y, double angle, int color) {
        int ink = INK;
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(x, y);
        matrix.rotate((float) (angle + Math.PI / 4));
        draw.fill(-6, -6, 6, -2, ink);
        draw.fill(2, -6, 6, 6, ink);
        draw.fill(-5, -5, 5, -3, color);
        draw.fill(3, -5, 5, 5, color);
        matrix.popMatrix();
    }
}
