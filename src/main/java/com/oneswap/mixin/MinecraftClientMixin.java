package com.oneswap.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.oneswap.core.SwapController;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {

    @WrapMethod(method = "doAttack")
    private boolean oneswap$doAttack(Operation<Boolean> original) {
        return SwapController.getInstance().onAttackInput((MinecraftClient) (Object) this, original::call);
    }

    @Inject(method = "doItemUse", at = @At("HEAD"), cancellable = true)
    private void oneswap$beforeDoItemUse(CallbackInfo ci) {
        if (SwapController.getInstance().claimsUseInput((MinecraftClient) (Object) this)) {
            ci.cancel();
        }
    }
}
