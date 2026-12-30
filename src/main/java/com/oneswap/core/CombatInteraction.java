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

import java.util.function.Consumer;

/** 将临时朝向和攻击计时限制在一次同步交互中，普通模式只调用原版方法。 */
final class CombatInteraction {
    private CombatInteraction() {
    }

    static ActionResult use(MinecraftClient mc, ClientPlayerEntity player, HotbarUse.Aim aim) {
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
            sendLook(player, yaw, pitch);
        }
    }

    static void stab(MinecraftClient mc, ClientPlayerEntity player, PiercingWeaponComponent piercing) {
        OneSwapConfig cfg = OneSwapConfig.get();
        float offset = cfg.directionalLunge() && !player.isGliding() && !player.isTouchingWater()
                ? LungeDirection.yawOffset(mc) : 0;
        LivingEntityAccessor timer = cfg.resetLungeCharge() ? (LivingEntityAccessor) player : null;
        int ticks = timer == null ? 0 : timer.oneswap$getTicksSinceLastAttack();
        try {
            if (offset == 0) mc.interactionManager.attackWithPiercingWeapon(piercing);
            else withLook(player, new HotbarUse.Aim(MathHelper.wrapDegrees(player.getYaw() + offset), player.getPitch()),
                    () -> mc.interactionManager.attackWithPiercingWeapon(piercing));
        } finally {
            if (timer != null) timer.oneswap$setTicksSinceLastAttack(ticks);
        }
    }

    /** 松弦和前刺的原版动作包都不携带角度，服务端按动作前最后一次同步的朝向结算。 */
    static void withLook(ClientPlayerEntity player, HotbarUse.Aim aim, Runnable action) {
        if (!OneSwapConfig.get().cheatsActive()) {
            action.run();
            return;
        }
        var original = new HotbarUse.Aim(player.getYaw(), player.getPitch());
        oriented(aim, original, angle -> sendLook(player, angle.yaw(), angle.pitch()), action);
    }

    static void oriented(HotbarUse.Aim aim, HotbarUse.Aim original, Consumer<HotbarUse.Aim> send, Runnable action) {
        send.accept(aim.yaw() == null ? new HotbarUse.Aim(original.yaw(), aim.pitch()) : aim);
        try {
            action.run();
        } finally {
            send.accept(original);
        }
    }

    private static void sendLook(ClientPlayerEntity player, float yaw, float pitch) {
        player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                yaw, pitch, player.isOnGround(), player.horizontalCollision));
    }
}
