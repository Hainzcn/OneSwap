package com.oneswap.core;

import com.oneswap.config.ActionTiming;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;

/** 仅持有斧击之后待出的补锤。每次出手复核原目标、当前选槽和砸击资格。 */
final class ShieldSlam {
    private MeleePlan pending;
    private int remaining;

    boolean pending() {
        return pending != null;
    }

    void start(MinecraftClient mc, MeleePlan plan, int delay) {
        pending = plan;
        remaining = delay;
        if (delay == 0) {
            tick(mc);
        }
    }

    void tick(MinecraftClient mc) {
        if (pending == null) {
            return;
        }
        MeleePlan plan = pending;
        ClientPlayerEntity player = mc.player;
        Entity target = plan.target();
        OneSwapConfig cfg = OneSwapConfig.get();
        boolean valid = cfg.autoSlam() && player != null && mc.world != null && mc.interactionManager != null && mc.currentScreen == null
                && player.isAlive() && !player.isSpectator() && !player.isUsingItem()
                && player.getInventory().getSelectedSlot() == plan.followUp()
                && player.getMainHandStack().isOf(Items.MACE) && MaceEvaluator.canSmash(player, cfg)
                && target.isAlive() && !target.isRemoved() && target.getEntityWorld() == mc.world
                && player.canInteractWithEntity(target, 0.0) && player.canSee(target);
        if (valid && --remaining > 0) {
            return;
        }
        pending = null;
        try {
            if (valid) {
                mc.interactionManager.attackEntity(player, target);
                player.swingHand(Hand.MAIN_HAND);
            }
        } finally {
            ReturnScheduler.restore(mc, valid ? ActionTiming.MACE : ActionTiming.IMMEDIATE, plan.followUp(), plan.origin());
        }
    }

    void clear() {
        pending = null;
    }
}
