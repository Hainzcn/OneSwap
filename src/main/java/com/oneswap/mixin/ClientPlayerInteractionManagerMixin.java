package com.oneswap.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.oneswap.core.AimAssist;
import com.oneswap.core.AttackMemory;
import com.oneswap.core.CursorGuard;
import com.oneswap.core.HotbarUse;
import com.oneswap.core.MaceWindow;
import com.oneswap.core.OffhandCoordinator;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin {

    @Inject(method = "attackEntity", at = @At("HEAD"))
    private void oneswap$observeAttack(PlayerEntity player, Entity target, CallbackInfo ci) {
        AimAssist.onAttack(player);
        AttackMemory.melee(player, target);
        if (player == MinecraftClient.getInstance().player && !player.isOnGround() && player.getMainHandStack().isOf(Items.MACE)) {
            MaceWindow.recordAttack();
        }
    }

    @WrapMethod(method = "stopUsingItem")
    private void oneswap$release(PlayerEntity player, Operation<Void> original) {
        AimAssist.release(player, () -> original.call(player));
    }

    @WrapMethod(method = "interactItem")
    private ActionResult oneswap$observeItemUse(PlayerEntity player, Hand hand, Operation<ActionResult> original) {
        Item item = player.getStackInHand(hand).getItem();
        boolean charged = AttackMemory.chargedCrossbow(player, hand);
        ActionResult result = original.call(player, hand);
        MinecraftClient mc = MinecraftClient.getInstance();
        if (result.isAccepted() && player == mc.player) {
            if (hand == Hand.OFF_HAND && item == Items.FIREWORK_ROCKET && !player.isInCreativeMode()) {
                OffhandCoordinator.fireworkUsed();
            }
            if (charged) AttackMemory.rememberShot(mc);
            HotbarUse.onItemUse(mc, item);
        }
        return result;
    }

    @Inject(method = "clickSlot", at = @At("HEAD"))
    private void oneswap$beforeClickSlot(int syncId, int slotId, int button, SlotActionType actionType,
                                         PlayerEntity player, CallbackInfo ci) {
        if (player != null && MinecraftClient.getInstance().currentScreen != null) {
            var slots = player.currentScreenHandler.slots;
            var slot = slotId >= 0 && slotId < slots.size() ? slots.get(slotId) : null;
            if (actionType == SlotActionType.SWAP && button == PlayerInventory.OFF_HAND_SLOT
                    || slot != null && slot.inventory == player.getInventory() && slot.getIndex() == PlayerInventory.OFF_HAND_SLOT) {
                OffhandCoordinator.manualChange();
            }
        }
        CursorGuard.beforeClick(player == null ? null : player.currentScreenHandler, slotId);
    }

    @Inject(method = "clickSlot", at = @At("RETURN"))
    private void oneswap$afterClickSlot(int syncId, int slotId, int button, SlotActionType actionType,
                                        PlayerEntity player, CallbackInfo ci) {
        CursorGuard.afterClick(player == null ? null : player.currentScreenHandler);
    }
}
