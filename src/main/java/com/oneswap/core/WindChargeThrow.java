package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;
import net.minecraft.client.network.ClientPlayerEntity;

/** 投掷快捷栏中的风弹；自动模式只在物品交互期间应用配置俯角。 */
public final class WindChargeThrow {
    private WindChargeThrow() {
    }

    /** 前置条件通过后投掷，并按配置恢复原快捷栏。 */
    public static HotbarUse.Result throwOne(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.windChargeThrow) {
            return HotbarUse.Result.BLOCKED;
        }
        HotbarUse.Aim aim = cfg.autoWindCharge()
                ? HotbarUse.Aim.pitch(cfg.windChargeAimPitch)
                : null;
        HotbarUse.Result result = HotbarUse.perform(mc, Items.WIND_CHARGE, aim,
                cfg.windChargeReturnSlot ? HotbarUse.Return.TIMED : HotbarUse.Return.KEEP);
        // C 在 tick 末尾触发，请求由下一次 tickMovement 消费。
        if (result == HotbarUse.Result.USED && aim != null && mc.player.isOnGround()) {
            JumpInjection.request(mc.player, JumpInjection.Source.WIND);
        }
        return result;
    }
}
