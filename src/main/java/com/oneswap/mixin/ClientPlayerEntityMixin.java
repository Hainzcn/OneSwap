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
     * 把 {@code PlayerInput.jump} 点亮一 tick，之后完全交给原版跳跃逻辑。
     *
     * <p>插在 {@code Input.tick()} 之后：更早会被 {@code KeyboardInput.tick()} 覆写，更晚这一
     * tick 的运动已经算完。只点亮、不制造第二次上升沿——创造模式的飞行开关也看这个信号，
     * 双击会切成悬停。展翼由 {@link TakeoffSequence} 在顶点直接发包。</p>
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
