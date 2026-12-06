package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

/** 快捷栏上方的单行提示，统一受「快捷栏提示」开关控制。 */
public final class Overlay {
    private Overlay() {
    }

    /** 失败提示：红色。调用方只在需要提示的结果上调用。 */
    public static void error(MinecraftClient mc, String translationKey) {
        show(mc, Text.translatable(translationKey).formatted(Formatting.RED));
    }

    public static void show(MinecraftClient mc, Text message) {
        if (!OneSwapConfig.get().showToggleMessage || mc.inGameHud == null) {
            return;
        }
        mc.inGameHud.setOverlayMessage(message, false);
    }
}
