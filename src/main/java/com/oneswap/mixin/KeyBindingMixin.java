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

/** 冲突的原版换手绑定需要清空积压次数。只有实际消费的换手输入才撤销副手借用。 */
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
