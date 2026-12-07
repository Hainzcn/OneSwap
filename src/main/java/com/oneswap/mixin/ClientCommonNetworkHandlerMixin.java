package com.oneswap.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.oneswap.core.QuickThrow;
import com.oneswap.core.SwapController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientCommonNetworkHandler;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.math.MathHelper;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(ClientCommonNetworkHandler.class)
public class ClientCommonNetworkHandlerMixin {
    @Shadow
    @Final
    protected MinecraftClient client;

    @WrapMethod(method = "sendPacket")
    private void oneswap$adjustOutgoingPacket(Packet<?> packet, Operation<Void> original) {
        ClientPlayerEntity player = client.player;
        if (player == null) {
            original.call(packet);
            return;
        }
        if (packet instanceof PlayerInteractItemC2SPacket interact) {
            oneswap$aimThrow(player, interact, original);
            return;
        }
        if (packet instanceof PlayerActionC2SPacket action
                && action.getAction() == PlayerActionC2SPacket.Action.STAB) {
            Float yawOffset = SwapController.getInstance().consumeLungeYawOffset(player);
            if (yawOffset != null) {
                oneswap$reaimLunge(player, packet, yawOffset, original);
                return;
            }
        }
        original.call(packet);
    }

    /**
     * 一键投掷：把这一次交互包的朝向换成待消费的角度。
     *
     * <p>原版使用物品时会更新服务端朝向。交互结束后立即恢复，静止视角也能正确出手。
     * yaw 与 pitch 都可能在 {@link QuickThrow.Aim} 里给出：珍珠风弹要按珍珠的实际漂移
     * 微调水平朝向，只改俯角做不到。</p>
     */
    private static void oneswap$aimThrow(ClientPlayerEntity player, PlayerInteractItemC2SPacket interact,
                                         Operation<Void> original) {
        QuickThrow.Aim aim = QuickThrow.consumeAim(interact.getHand());
        if (aim == null) {
            original.call(interact);
            return;
        }

        float yaw = interact.getYaw();
        float pitch = interact.getPitch();
        float aimedYaw = aim.yaw() != null ? aim.yaw() : yaw;
        float aimedPitch = aim.pitch() != null ? aim.pitch() : pitch;
        if (aimedYaw == yaw && aimedPitch == pitch) {
            original.call(interact);
            return;
        }

        // 恢复包必须用原值构造：交互包本身马上就被改成别家的角度了
        var restoreLook = new PlayerMoveC2SPacket.LookAndOnGround(yaw, pitch, player.isOnGround(),
                player.horizontalCollision);
        var accessor = (PlayerInteractItemC2SPacketAccessor) (Object) interact;
        accessor.oneswap$setYaw(aimedYaw);
        accessor.oneswap$setPitch(aimedPitch);
        original.call(interact);
        original.call(restoreLook);
    }

    /**
     * 八向突进：STAB 包前后各夹一个只改朝向的移动包，让服务端这一下读到偏转后的 yaw。
     *
     * <p>{@code PlayerActionC2SPacket} 本身不带朝向，服务端冲量方向取
     * {@code Entity#getRotationVector()}，只能靠前置的 look 包改。恢复包紧跟在同一 tick：
     * 服务端先处理两个 look、再处理 STAB，随后的移动结算读到的仍是原朝向，不会影响
     * 这一 tick 的输入换算。突刺射线用的是 {@code headYaw}，它要等 {@code tickMovement}
     * 才同步，所以判定仍留在原视角方向。</p>
     */
    private static void oneswap$reaimLunge(ClientPlayerEntity player, Packet<?> stab, float yawOffset,
                                           Operation<Void> original) {
        float yaw = player.getYaw();
        float pitch = player.getPitch();
        boolean onGround = player.isOnGround();
        boolean collision = player.horizontalCollision;
        float aimed = MathHelper.wrapDegrees(yaw + yawOffset);
        original.call(new PlayerMoveC2SPacket.LookAndOnGround(aimed, pitch, onGround, collision));
        original.call(stab);
        original.call(new PlayerMoveC2SPacket.LookAndOnGround(yaw, pitch, onGround, collision));
    }
}
