package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.WindChargeMode;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

/** 投掷快捷栏中的风弹；自动模式仅改写本次主手交互包的俯角，不改变玩家视角。 */
public final class WindChargeThrow {
    private WindChargeThrow() {
    }

    /** 前置条件通过后投掷，并按配置恢复原快捷栏。 */
    public static QuickThrow.Result throwOne(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.windChargeThrow) {
            return QuickThrow.Result.BLOCKED;
        }
        QuickThrow.Aim aim = cfg.windChargeMode == WindChargeMode.AUTO
                ? QuickThrow.Aim.pitch(cfg.windChargeAimPitch)
                : null;
        QuickThrow.Result result = QuickThrow.perform(mc, QuickThrow.WIND_CHARGE, aim,
                cfg.windChargeReturnSlot);
        // C 在 tick 末尾触发，请求由下一次 tickMovement 消费。
        if (result == QuickThrow.Result.THROWN && aim != null && mc.player.isOnGround()) {
            JumpInjection.request(mc.player, JumpInjection.Source.WIND);
        }
        return result;
    }
}
