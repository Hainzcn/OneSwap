package com.oneswap.mixin;

import com.oneswap.OneSwapClient;
import com.oneswap.core.OffhandCoordinator;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 接管原版「交换主副手」键。
 *
 * <p>F 在本模组里是胸甲槽的主键，原版换手必须彻底消失：不是在原版处理前排空事件，
 * 而是在按键语义这一层就不再返回「按下过」。界面开着时原版不处理按键，积压的事件会在
 * 关界面那一 tick 补发，只有在这一层拦截才能与 tick 顺序、界面开关无关。</p>
 *
 * <p>只拦 {@code options.swapHandsKey} 这一个实例，并把积压的 {@code timesPressed} 清零。</p>
 */
@Mixin(KeyBinding.class)
public abstract class KeyBindingMixin {

    @Shadow
    private int timesPressed;

    @Inject(method = "wasPressed", at = @At("HEAD"), cancellable = true)
    private void oneswap$claimSwapHandsKey(CallbackInfoReturnable<Boolean> cir) {
        if (!OneSwapClient.claimsSwapHandsKey((KeyBinding) (Object) this)) {
            return;
        }
        timesPressed = 0;
        cir.setReturnValue(false);
    }

    @Inject(method = "wasPressed", at = @At("RETURN"))
    private void oneswap$manualSwap(CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ()) return;
        var mc = MinecraftClient.getInstance();
        if (mc != null && mc.options != null && (Object) this == mc.options.swapHandsKey) {
            OffhandCoordinator.manualChange();
        }
    }
}
