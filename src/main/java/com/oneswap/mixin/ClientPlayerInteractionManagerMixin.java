package com.oneswap.mixin;

import com.oneswap.core.SwapController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin {

    @Unique
    private boolean oneswap$swappedForAttack;

    /**
     * HEAD：在 attackEntity 内部发包之前换槽，包序被强制成 SetCarriedItem -> Interact。
     */
    @Inject(method = "attackEntity", at = @At("HEAD"))
    private void oneswap$beforeAttack(PlayerEntity player, Entity target, CallbackInfo ci) {
        if (player instanceof ClientPlayerEntity clientPlayer) {
            MinecraftClient mc = MinecraftClient.getInstance();
            this.oneswap$swappedForAttack = SwapController.getInstance().onPreAttack(mc, clientPlayer);
        }
    }

    /**
     * RETURN：所有 return 路径都会走到这里（TAIL 只覆盖最后一条，遇到提前 return 会把玩家卡在锤子上）。
     * 此时攻击包已经发出，可以安全回切。
     */
    @Inject(method = "attackEntity", at = @At("RETURN"))
    private void oneswap$afterAttack(PlayerEntity player, Entity target, CallbackInfo ci) {
        if (player instanceof ClientPlayerEntity clientPlayer) {
            boolean swapped = this.oneswap$swappedForAttack;
            this.oneswap$swappedForAttack = false;
            SwapController.getInstance().onPostAttack(MinecraftClient.getInstance(), clientPlayer, swapped);
        }
    }
}
