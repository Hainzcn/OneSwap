package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;

/**
 * 末影珍珠一键投掷：把快捷栏里的珍珠按玩家视角投出，再切回原槽。
 *
 * <p>出手方向完全由交互包里的 yaw/pitch 决定，单点投掷不改写角度，服务端按玩家自己的朝向
 * 生成珍珠。珍珠有原版使用冷却，冷却内的按下静默忽略。</p>
 */
public final class PearlThrow {
    private PearlThrow() {
    }

    public static HotbarUse.Result throwOne(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.pearlThrow) {
            return HotbarUse.Result.BLOCKED;
        }
        // 珍珠一次只丢一颗，投完就回原槽，不留在珍珠那一格
        return HotbarUse.perform(mc, Items.ENDER_PEARL, null, HotbarUse.Return.TIMED);
    }
}
