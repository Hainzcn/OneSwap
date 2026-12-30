package com.oneswap.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.oneswap.core.MeleePlan;
import com.oneswap.core.SwapController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {
    // 此时原版已检查攻击冷却、射线与骑乘状态，尚未缓存主手物品。
    @Inject(method = "doAttack", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/network/ClientPlayerEntity;getStackInHand(Lnet/minecraft/util/Hand;)Lnet/minecraft/item/ItemStack;"),
            cancellable = true)
    private void oneswap$planAttack(CallbackInfoReturnable<Boolean> cir,
                                    @Share("oneswapAttack") LocalRef<MeleePlan> attack) {
        MeleePlan plan = SwapController.getInstance().prepareAttack((MinecraftClient) (Object) this);
        if (plan == MeleePlan.CONSUMED) {
            cir.setReturnValue(false);
        } else {
            attack.set(plan);
        }
    }

    @WrapOperation(method = "doAttack", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/network/ClientPlayerInteractionManager;attackEntity(Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/entity/Entity;)V"))
    private void oneswap$attackEntity(ClientPlayerInteractionManager manager, PlayerEntity player, Entity target,
                                       Operation<Void> original, @Share("oneswapAttack") LocalRef<MeleePlan> attack) {
        SwapController.getInstance().onEntityAttack((MinecraftClient) (Object) this, target, attack.get(),
                () -> original.call(manager, player, target));
    }

    @Inject(method = "doItemUse", at = @At("HEAD"), cancellable = true)
    private void oneswap$beforeDoItemUse(CallbackInfo ci) {
        if (SwapController.getInstance().claimsUseInput((MinecraftClient) (Object) this)) {
            ci.cancel();
        }
    }
}
