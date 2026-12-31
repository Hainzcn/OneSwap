package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimGuide;
import com.oneswap.core.CombatScene;
import com.oneswap.core.HudView;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** HUD 只消费 tick 生成的状态，按原版缩放后的窗口坐标绘制。 */
public final class CombatHud {
    private static final TargetFrames TARGETS = new TargetFrames();
    private static final HudLayout LAYOUT = new HudLayout();
    private static final ThreatMotion THREATS = new ThreatMotion();
    private static final AimMotion MOTION = new AimMotion();
    private static final int INK = 0xC0101520;
    private static CombatFrame pending;

    private CombatHud() {
    }

    public static Set<UUID> frameHits() {
        return TARGETS.frameHits(AimGuide.current());
    }

    public static void reset() {
        pending = null;
        THREATS.reset();
        MOTION.reset();
        TARGETS.reset();
        LAYOUT.reset();
    }

    public static void suspend(MinecraftClient mc) {
        pending = null;
        if (mc.isPaused() && !mc.options.hudHidden && OneSwapConfig.get().hudActive()
                && OneSwapConfig.get().threatAwareness) THREATS.pause(System.nanoTime() / 1_000_000);
        else reset();
    }

    // 1.21.11 在绘制 HUD 前已清空 WorldRenderState，仅将本帧的采样结果交给下一次 HUD 回调。
    static CombatFrame prepare(MinecraftClient mc, CombatScene scene, float progress, AimProjection.World world) {
        pending = CombatFrame.capture(mc, scene, progress, world, MOTION, THREATS);
        return pending;
    }

    public static void render(DrawContext draw) {
        var mc = MinecraftClient.getInstance();
        var sample = pending;
        pending = null;
        if (sample == null || sample.scene() != AimGuide.current() || !CombatScene.active(mc)) {
            suspend(mc);
            return;
        }
        long now = System.nanoTime();
        var cfg = OneSwapConfig.get();
        var aim = sample.aim();
        var view = sample.view();
        if (sample.old() == null) LAYOUT.reset();
        var forecast = new ForecastHud(mc, draw, sample, view, LAYOUT);
        if (aim != null) {
            forecast.render(cfg);
            if (aim.area() != null) forecast.area(aim.area(), sample.color());
        }
        if (cfg.threatAwareness) ThreatArcs.draw(draw, sample.arcs(), LAYOUT);
        if (cfg.dangerWarning) forecast.warnings();
        TARGETS.draw(draw, forecast, sample, now, cfg);
        if (cfg.arrowGuide && cfg.secondaryCount > 0) forecast.guides(cfg);
        if (aim != null) aim(draw, aim, cfg, now, sample.color(), view);
        LAYOUT.render();
        AimGuide.recordFrame(System.nanoTime() - now);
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
