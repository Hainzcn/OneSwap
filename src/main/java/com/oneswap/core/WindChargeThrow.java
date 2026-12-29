package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

/** 投掷快捷栏中的风弹；自动模式只在物品交互期间应用配置俯角。 */
public final class WindChargeThrow {
    private WindChargeThrow() {
    }

    /** 前置条件通过后投掷，并按配置恢复原快捷栏。 */
    public static QuickThrow.Result throwOne(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.windChargeThrow) {
            return QuickThrow.Result.BLOCKED;
        }
        QuickThrow.Aim aim = cfg.autoWindCharge()
                ? QuickThrow.Aim.pitch(cfg.windChargeAimPitch)
                : null;
        QuickThrow.Result result = QuickThrow.perform(mc, QuickThrow.WIND_CHARGE, aim,
                cfg.windChargeReturnSlot ? QuickThrow.Return.TIMED : QuickThrow.Return.KEEP);
        // C 在 tick 末尾触发，请求由下一次 tickMovement 消费。
        if (result == QuickThrow.Result.THROWN && aim != null && mc.player.isOnGround()) {
            JumpInjection.request(mc.player, JumpInjection.Source.WIND);
        }
        return result;
    }
}
