package com.oneswap.mixin;

import com.oneswap.core.CursorGuard;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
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
}
