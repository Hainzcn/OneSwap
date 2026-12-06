package com.oneswap.mixin;

import com.oneswap.core.ItemNameOverlay;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.hud.InGameHud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在 {@link InGameHud#tick} 收尾处改写「物品名」那两个字段。
 *
 * <p>必须在 RETURN：原版 tick 的最后一行是 {@code currentStack = 选中格}，写在其后才能盖住它。</p>
 */
@Mixin(InGameHud.class)
public class InGameHudMixin {

    @Inject(method = "tick(Z)V", at = @At("RETURN"))
    private void oneswap$applyItemNameOverlay(boolean paused, CallbackInfo ci) {
        ItemNameOverlay.tick((InGameHud) (Object) this, MinecraftClient.getInstance());
    }
}
