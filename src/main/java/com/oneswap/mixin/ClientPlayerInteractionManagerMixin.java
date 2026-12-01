package com.oneswap.mixin;

import com.oneswap.core.CursorGuard;
import com.oneswap.core.SwapController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.screen.slot.SlotActionType;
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
     *
     * <p>把 {@code target} 一路带下去：选锤要看它的护甲与血量（破甲对裸甲目标毫无价值，
     * 高护甲目标则可能反过来压过致密），只读不写。</p>
     */
    @Inject(method = "attackEntity", at = @At("HEAD"))
    private void oneswap$beforeAttack(PlayerEntity player, Entity target, CallbackInfo ci) {
        if (player instanceof ClientPlayerEntity clientPlayer) {
            MinecraftClient mc = MinecraftClient.getInstance();
            this.oneswap$swappedForAttack = SwapController.getInstance().onPreAttack(mc, clientPlayer, target);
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

    /**
     * 所有背包点击的唯一漏斗：顺手记下「光标上的东西是从哪一格拿起来的」。
     *
     * <p>只读观察，不改任何状态——{@link CursorGuard} 靠这对 HEAD/RETURN 比较「点击前后光标
     * 空不空」来判断来源，关界面时据此把它放回原位。放在这里而不是 {@code ScreenHandler#onSlotClick}，
     * 是因为那边服务端也会走，而这件事只对客户端有意义。</p>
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
