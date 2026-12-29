package com.oneswap.mixin;

import com.oneswap.core.CursorGuard;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.screen.slot.SlotActionType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin {

    /**
     * 所有背包点击的唯一漏斗：记下「光标上的东西是从哪一格拿起来的」。
     *
     * <p>只读观察，不改状态。放在这里而不是 {@code ScreenHandler#onSlotClick}，是因为那边
     * 服务端也会走，而这件事只对客户端有意义。</p>
     */
    @Inject(method = "clickSlot", at = @At("HEAD"))
    private void oneswap$beforeClickSlot(int syncId, int slotId, int button, SlotActionType actionType,
                                         PlayerEntity player, CallbackInfo ci) {
        CursorGuard.beforeClick(player == null ? null : player.currentScreenHandler, slotId);
    }

    @Inject(method = "clickSlot", at = @At("RETURN"))
    private void oneswap$afterClickSlot(int syncId, int slotId, int button, SlotActionType actionType,
                                        PlayerEntity player, CallbackInfo ci) {
        CursorGuard.afterClick(player == null ? null : player.currentScreenHandler);
    }
}
