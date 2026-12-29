package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.LivingEntityAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.type.PiercingWeaponComponent;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;

/** 将临时朝向和攻击计时限制在一次同步交互中，普通模式只调用原版方法。 */
final class CombatInteraction {
    private CombatInteraction() {
    }

    static ActionResult use(MinecraftClient mc, ClientPlayerEntity player, QuickThrow.Aim aim) {
        if (aim == null) {
            return mc.interactionManager.interactItem(player, Hand.MAIN_HAND);
        }
        if (!OneSwapConfig.get().cheatsActive()) {
            return ActionResult.FAIL;
        }
        float yaw = player.getYaw();
        float pitch = player.getPitch();
        // 1.21.11 的 interactItem 先读取玩家角度构造包，再用同一玩家执行本地物品射线。
        try {
            player.setYaw(aim.yaw() == null ? yaw : aim.yaw());
            player.setPitch(aim.pitch());
            return mc.interactionManager.interactItem(player, Hand.MAIN_HAND);
        } finally {
            player.setYaw(yaw);
            player.setPitch(pitch);
            sendLook(player, yaw);
        }
    }

    static void stab(MinecraftClient mc, ClientPlayerEntity player, PiercingWeaponComponent piercing) {
        OneSwapConfig cfg = OneSwapConfig.get();
        float offset = cfg.directionalLunge() && !player.isGliding() && !player.isTouchingWater()
                ? LungeDirection.yawOffset(mc) : 0;
        float yaw = player.getYaw();
        LivingEntityAccessor timer = cfg.resetLungeCharge() ? (LivingEntityAccessor) player : null;
        int ticks = timer == null ? 0 : timer.oneswap$getTicksSinceLastAttack();
        try {
            if (offset != 0) {
                sendLook(player, MathHelper.wrapDegrees(yaw + offset));
            }
            mc.interactionManager.attackWithPiercingWeapon(piercing);
        } finally {
            if (timer != null) {
                timer.oneswap$setTicksSinceLastAttack(ticks);
            }
            if (offset != 0) {
                sendLook(player, yaw);
            }
        }
    }

    private static void sendLook(ClientPlayerEntity player, float yaw) {
        player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                yaw, player.getPitch(), player.isOnGround(), player.horizontalCollision));
    }
}
