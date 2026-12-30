package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimGuide;
import com.oneswap.core.CombatScene;
import com.oneswap.core.MaceWindow;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.text.Text;

import java.util.List;

/** HUD 只消费 tick 生成的状态，按原版缩放后的窗口坐标绘制。 */
public final class CombatHud {
    private static final TargetFrames TARGETS = new TargetFrames();
    private static final AimMotion MOTION = new AimMotion();
    private static final int MINT = 0xFF74F7BC;
    private static final int GOLD = 0xFFFFD478;
    private static final int RED = 0xFFFF7474;
    private static final int VIOLET = 0xFFD6ACFF;
    private static final int BLUE = 0xFF85D5FF;
    private static final int INK = 0xC0101520;

    private CombatHud() {
    }

    public static void reset() {
        MOTION.reset();
        TARGETS.reset();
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
        ForecastHud forecast = new ForecastHud(mc, draw, frame);
        if (frame != null) {
            forecast.render(cfg);
            if (frame.area() != null) {
                forecast.area(frame.area(), frame.marker().kind() == AimGuide.Kind.PEARL ? VIOLET : BLUE);
            }
        }
        if (cfg.arrowGuide && cfg.projectileTrail) {
            forecast.path(scene.path(), old == null ? List.of() : old.path(), 0xFFE9B4, t);
        }
        TARGETS.draw(mc, draw, forecast, scene, old, t, now, cfg);
        if (cfg.arrowGuide && cfg.secondaryCount > 0) forecast.guides(scene, old, t, cfg);
        if (frame != null) aim(draw, mc, frame, cfg, now);
        int cx = draw.getScaledWindowWidth() / 2;
        int cy = draw.getScaledWindowHeight() / 2;
        if (cfg.maceGuide && scene.cue() == MaceWindow.Cue.MISSED) {
            caption(draw, mc, cx, cy, "oneswap.hud.missed", RED);
        } else if (cfg.maceGuide && scene.cue() == MaceWindow.Cue.DETACH) {
            caption(draw, mc, cx, cy, "oneswap.hud.detach", BLUE);
        }
    }

    private static void aim(DrawContext draw, MinecraftClient mc, AimMotion.Frame frame, OneSwapConfig cfg, long now) {
        var marker = frame.marker();
        int width = draw.getScaledWindowWidth();
        int height = draw.getScaledWindowHeight();
        var point = AimProjection.project(mc.gameRenderer, marker.direction(), width, height);
        if (point == null) {
            return;
        }
        float x = point.x();
        float y = point.y();
        Text label = switch (marker.kind()) {
            case PEARL -> Text.translatable("oneswap.hud.pearl");
            case CHARGE -> Text.translatable("oneswap.hud.wind");
            case COUNTDOWN -> Text.translatable("oneswap.hud.countdown", marker.ticks());
            case ARROW -> Text.translatable("oneswap.hud.arrow");
            case WATER -> Text.translatable("oneswap.hud.water");
            case WIND -> Text.translatable("oneswap.hud.landingWind");
            case SNOW -> Text.translatable("oneswap.hud.snow");
        };
        int ink = frame.tint(INK);
        int color = frame.tint(switch (marker.kind()) {
            case PEARL -> VIOLET;
            case COUNTDOWN -> GOLD;
            case ARROW -> MINT;
            default -> BLUE;
        });
        if (point.edge()) {
            chevron(draw, x, y, Math.atan2(y - height / 2, x - width / 2), color, ink);
        } else {
            if (marker.kind() == AimGuide.Kind.ARROW) {
                var field = frame.current().heat();
                float bound = AimProjection.diameter(mc.gameRenderer, field, width, height);
                float size = MOTION.diameter(Math.clamp(bound, 4, cfg.aimWidth), now);
                float brightness = Math.min(1, 0.55f + field.peak() * 1.125f);
                int tint = color & 0xFF000000 | Math.round(116 * brightness) << 16
                        | Math.round(247 * brightness) << 8 | Math.round(188 * brightness);
                rangedDiamond(draw, x, y, size, cfg.aimThickness, tint, bound < 4);
                return;
            }
            diamond(draw, x, y, color, ink);
        }
        int textWidth = mc.textRenderer.getWidth(label);
        int left = Math.round(x + 12 + textWidth <= width - 5 ? x + 12 : x - 12 - textWidth);
        int top = Math.round(y) - 4;
        if (left < width / 2 + 20 && left + textWidth > width / 2 - 20 && Math.abs(y - height / 2) < 40) {
            top = height / 2 - 24;
        }
        draw.fill(left - 3, top - 2, left + textWidth + 3, top + 11, ink);
        draw.drawTextWithShadow(mc.textRenderer, label, left, top, color);
    }

    static void rangedDiamond(DrawContext draw, float x, float y, float size, int line, int tint, boolean limited) {
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(x, y);
        matrix.rotate((float) Math.PI / 4);
        float side = size * 0.70710678f;
        TargetFrames.square(draw, side, Math.min(line, (side - 0.8f) / 2), tint);
        if (limited) {
            draw.fill(-1, -4, 1, -3, tint);
            draw.fill(-4, -1, -3, 1, tint);
        }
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

    private static void chevron(DrawContext draw, float x, float y, double angle, int color, int ink) {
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

    private static void caption(DrawContext draw, MinecraftClient mc, int cx, int cy, String key, int color) {
        Text label = Text.translatable(key);
        int half = mc.textRenderer.getWidth(label) / 2 + 6;
        int y = cy + 20;
        draw.fill(cx - half, y, cx + half, y + 14, INK);
        draw.fill(cx - half, y, cx - half + 2, y + 14, color);
        draw.drawCenteredTextWithShadow(mc.textRenderer, label, cx, y + 3, color);
        for (int side = -1; side <= 1; side += 2) {
            int x = cx + side * 13;
            draw.fill(x - 1, cy - 4, x + 2, cy + 5, INK);
            draw.fill(x, cy - 3, x + 1, cy + 4, color);
        }
    }
}
