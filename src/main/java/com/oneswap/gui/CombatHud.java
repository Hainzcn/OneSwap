package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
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
