package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;

/** 每刻只分派一个投掷意图。原版已接受的手动操作和单次投掷优先于自动队列。 */
public final class ThrowController {
    enum Input { MANUAL, WIND, PEARL, PREVIEW, DIAGONAL, VERTICAL, CONTINUE }

    private ThrowController() {
    }

    static Input choose(OneSwapConfig cfg, boolean used, boolean wind, boolean pearl, boolean diagonal, boolean vertical) {
        if (!cfg.enabled || used) {
            return Input.MANUAL;
        }
        if (wind && cfg.windChargeThrow) {
            return Input.WIND;
        }
        if (pearl && cfg.pearlThrow) {
            return Input.PEARL;
        }
        if (diagonal && cfg.autoDiagonalPearl()) {
            return Input.DIAGONAL;
        }
        if (diagonal && !cfg.cheatsActive() && cfg.diagonalPearl && cfg.hudActive() && cfg.pearlGuide) {
            return Input.PREVIEW;
        }
        return vertical && cfg.autoPearlCatch() ? Input.VERTICAL : Input.CONTINUE;
    }

    public static void tick(MinecraftClient mc, boolean wind, boolean pearl, boolean diagonal, boolean vertical) {
        OneSwapConfig cfg = OneSwapConfig.get();
        Input input = choose(cfg, HotbarUse.usedThisTick(), wind, pearl, diagonal, vertical);
        PearlCatch combo = PearlCatch.getInstance();
        switch (input) {
            case MANUAL -> combo.reset();
            case WIND -> {
                combo.reset();
                windCharge(mc, cfg);
            }
            case PEARL -> {
                combo.reset();
                if (HotbarUse.perform(mc, Items.ENDER_PEARL, null, HotbarUse.Return.TIMED) == HotbarUse.Result.NO_ITEM) {
                    Overlay.error(mc, "oneswap.pearl.noPearl");
                }
            }
            case PREVIEW -> {
                combo.reset();
                AimGuide.preview(mc);
            }
            case DIAGONAL, VERTICAL, CONTINUE -> {
                if (!combo.active() && input != Input.CONTINUE) {
                    combo.launch(mc, input == Input.DIAGONAL);
                }
                combo.onClientTick(mc);
            }
        }
        LandingAssist.tick(mc, input == Input.CONTINUE && !combo.active() && !HotbarUse.usedThisTick());
    }

    private static void windCharge(MinecraftClient mc, OneSwapConfig cfg) {
        HotbarUse.Aim aim = cfg.autoWindCharge() ? HotbarUse.Aim.pitch(cfg.windChargeAimPitch) : null;
        HotbarUse.Result result = HotbarUse.perform(mc, Items.WIND_CHARGE, aim,
                cfg.windChargeReturnSlot ? HotbarUse.Return.TIMED : HotbarUse.Return.KEEP);
        if (result == HotbarUse.Result.NO_ITEM) {
            Overlay.error(mc, "oneswap.windCharge.noCharge");
        } else if (result == HotbarUse.Result.USED && aim != null && mc.player.isOnGround()) {
            JumpInjection.request(mc.player, JumpInjection.Source.WIND);
        }
    }

    public static void reset() {
        PearlCatch.getInstance().reset();
        PearlTracker.reset();
        AimGuide.reset();
        LandingAssist.reset();
        HotbarUse.reset();
    }
}
