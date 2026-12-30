package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimGuide;
import com.oneswap.core.MaceWindow;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.text.Text;

/** HUD 只消费 tick 生成的状态，按原版缩放后的窗口坐标绘制。 */
public final class CombatHud {
    private static final int MINT = 0xFF74F7BC;
    private static final int GOLD = 0xFFFFD478;
    private static final int RED = 0xFFFF7474;
    private static final int VIOLET = 0xFFD6ACFF;
    private static final int BLUE = 0xFF85D5FF;
    private static final int INK = 0xC0101520;

    private CombatHud() {
    }

    public static void render(DrawContext draw, RenderTickCounter tick) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (!OneSwapConfig.get().hudActive() || mc.options.hudHidden || mc.currentScreen != null
                || mc.player == null || !mc.player.isAlive() || mc.player.isSpectator()
                || mc.getCameraEntity() != mc.player) {
            return;
        }
        int cx = draw.getScaledWindowWidth() / 2;
        int cy = draw.getScaledWindowHeight() / 2;
        float progress = tick.getTickProgress(false);
        AimGuide.Marker marker = AimGuide.current(progress);
        var shot = AimGuide.ranged();
        ForecastHud forecast = new ForecastHud(mc, draw, progress);
        if (AimGuide.windField() != null) {
            forecast.heat(AimGuide.windField(), null, OneSwapConfig.get().heatOpacity);
        }
        if (AimGuide.area() != null) {
            forecast.area(AimGuide.area(), marker.kind() == AimGuide.Kind.PEARL ? VIOLET : BLUE);
        } else if (MaceWindow.forecast() != null && marker == null) {
            forecast.area(MaceWindow.forecast(), GOLD);
        }
        if (shot != null) {
            forecast.render(shot, marker, OneSwapConfig.get());
        }
        if (marker != null) {
            aim(draw, mc, marker);
        }
        MaceWindow.Cue cue = MaceWindow.current();
        if (cue != null) {
            switch (cue) {
                case READY -> caption(draw, mc, cx, cy, "oneswap.hud.smash", MINT);
                case WAIT -> caption(draw, mc, cx, cy, "oneswap.hud.wait", GOLD);
                case MISSED -> caption(draw, mc, cx, cy, "oneswap.hud.missed", RED);
                case SHIELD -> caption(draw, mc, cx, cy, "oneswap.hud.shield", GOLD);
                case DETACH -> caption(draw, mc, cx, cy, "oneswap.hud.detach", BLUE);
            }
        }
    }

    private static void aim(DrawContext draw, MinecraftClient mc, AimGuide.Marker marker) {
        int width = draw.getScaledWindowWidth();
        int height = draw.getScaledWindowHeight();
        var point = AimProjection.project(mc.gameRenderer, marker.direction(), width, height);
        if (point == null) {
            return;
        }
        int x = point.x();
        int y = point.y();
        Text label = switch (marker.kind()) {
            case PEARL -> Text.translatable("oneswap.hud.pearl");
            case CHARGE -> Text.translatable("oneswap.hud.wind");
            case COUNTDOWN -> Text.translatable("oneswap.hud.countdown", marker.ticks());
            case ARROW -> Text.translatable("oneswap.hud.arrow");
            case WATER -> Text.translatable("oneswap.hud.water");
            case WIND -> Text.translatable("oneswap.hud.landingWind");
            case SNOW -> Text.translatable("oneswap.hud.snow");
        };
        int color = switch (marker.kind()) {
            case PEARL -> VIOLET;
            case COUNTDOWN -> GOLD;
            case ARROW -> MINT;
            default -> BLUE;
        };
        if (point.edge()) {
            chevron(draw, x, y, Math.atan2(y - height / 2, x - width / 2), color);
        } else {
            diamond(draw, x, y, color);
            if (marker.kind() == AimGuide.Kind.ARROW) {
                return;
            }
        }
        int textWidth = mc.textRenderer.getWidth(label);
        int left = x + 12 + textWidth <= width - 5 ? x + 12 : x - 12 - textWidth;
        int top = y - 4;
        if (left < width / 2 + 20 && left + textWidth > width / 2 - 20 && Math.abs(y - height / 2) < 40) {
            top = height / 2 - 24;
        }
        draw.fill(left - 3, top - 2, left + textWidth + 3, top + 11, INK);
        draw.drawTextWithShadow(mc.textRenderer, label, left, top, color);
    }

    private static void diamond(DrawContext draw, int x, int y, int color) {
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(x + 0.5F, y + 0.5F);
        matrix.rotate((float) Math.PI / 4);
        for (int i = 0; i < 4; i++) {
            draw.fill(-5, -5, 5, -2, INK);
            draw.fill(-4, -4, 4, -3, color);
            matrix.rotate((float) Math.PI / 2);
        }
        matrix.popMatrix();
    }

    private static void chevron(DrawContext draw, int x, int y, double angle, int color) {
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(x, y);
        matrix.rotate((float) (angle + Math.PI / 4));
        draw.fill(-6, -6, 6, -2, INK);
        draw.fill(2, -6, 6, 6, INK);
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
