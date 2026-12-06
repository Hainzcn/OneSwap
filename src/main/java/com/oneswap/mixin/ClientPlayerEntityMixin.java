package com.oneswap.mixin;

import com.oneswap.core.CursorGuard;
import com.oneswap.core.TakeoffSequence;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.PlayerInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在关闭包发送前归还光标物品，保证槽位仍属于当前界面。 */
@Mixin(ClientPlayerEntity.class)
public abstract class ClientPlayerEntityMixin {

    @Inject(method = "closeHandledScreen", at = @At("HEAD"))
    private void oneswap$returnCursorBeforeClose(CallbackInfo ci) {
        CursorGuard.returnBeforeClose(MinecraftClient.getInstance(), (ClientPlayerEntity) (Object) this);
    }

    /**
     * 起飞流程的起跳注入点——整条流程只点亮这一 tick。
     *
     * <p>插在 {@code Input.tick()} 之后：再早一步会被 {@code KeyboardInput.tick()} 从键盘
     * 状态重新覆写，再晚一步这一 tick 的运动已经算完。改写的是 {@code PlayerInput.jump}，
     * 之后完全交给原版：它自己决定要不要起跳、疾跑跳要不要加横向速度。</p>
     *
     * <p><b>只点亮、不制造双击。</b>原版展翼虽然也看 jump 上升沿，但创造模式的飞行开关
     * 看的是同一个东西，而且不限时间——注入「点亮→压灭→点亮」等于在 100ms 内按了两次
     * 空格，创造模式下玩家会被切成悬停而不是滑翔。展翼改由 {@link TakeoffSequence}
     * 在跳跃顶点直接按原版路径发 {@code START_FALL_FLYING}，这里就只剩起跳这一下。</p>
     *
     * <p>不模拟按键、也不改 {@code jumpKey}，所以玩家真实按住的空格不会被打断，
     * 也不会留下「按键卡住」的残留状态。</p>
     */
    @Inject(method = "tickMovement",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/input/Input;tick()V",
                    shift = At.Shift.AFTER))
    private void oneswap$injectTakeoffJump(CallbackInfo ci) {
        ClientPlayerEntity self = (ClientPlayerEntity) (Object) this;
        if (!TakeoffSequence.getInstance().consumeJumpInjection(self)) {
            return;
        }
        PlayerInput in = self.input.playerInput;
        self.input.playerInput = new PlayerInput(in.forward(), in.backward(), in.left(), in.right(),
                true, in.sneak(), in.sprint());
    }
}
