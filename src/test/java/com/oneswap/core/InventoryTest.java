package com.oneswap.core;

import com.oneswap.core.InventorySwapper.HotbarSwap;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.EntityEquipment;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.text.Text;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static com.oneswap.core.InventorySwapper.HotbarSwap.State.*;
import static org.junit.jupiter.api.Assertions.*;

class InventoryTest {
    private final PlayerInventory inventory = new PlayerInventory(null, new EntityEquipment());
    private final PlayerScreenHandler handler = new PlayerScreenHandler(inventory, false, null);

    @BeforeAll
    static void registries() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    @Test
    void realPlayerSlotsSeparateHotbarStorageAndOffhand() {
        for (int slot = 0; slot < 36; slot++) {
            int mapped = SlotLookup.screenSlot(handler, inventory, slot);
            assertEquals(slot < 9 ? slot + 36 : slot, mapped);
            assertTrue(SlotLookup.isMainSlot(handler.getSlot(mapped), inventory));
            assertEquals(slot >= 9, SlotLookup.isStorageSlot(handler.getSlot(mapped), inventory));
        }
        assertEquals(45, SlotLookup.screenSlot(handler, inventory, PlayerInventory.OFF_HAND_SLOT));
        assertFalse(SlotLookup.isMainSlot(handler.getSlot(45), inventory));
    }

    @Test
    void totemNeverTakesSelectedHandAndPrefersStorage() {
        inventory.setSelectedSlot(3);
        inventory.setStack(3, new ItemStack(Items.TOTEM_OF_UNDYING));
        assertEquals(-1, TotemRefill.findSpare(inventory));
        inventory.setStack(7, new ItemStack(Items.TOTEM_OF_UNDYING));
        assertEquals(7, TotemRefill.findSpare(inventory));
        inventory.setStack(35, new ItemStack(Items.TOTEM_OF_UNDYING));
        assertEquals(35, TotemRefill.findSpare(inventory));
    }

    @Test
    void temporaryWeaponMayWearOrBreakButManualChangesArePreserved() {
        var sword = new ItemStack(Items.DIAMOND_SWORD);
        var mace = new ItemStack(Items.MACE);
        var swap = new HotbarSwap(14, 3, sword.copy(), mace.copy());
        inventory.setStack(3, mace);
        inventory.setStack(14, sword);
        mace.setDamage(4);
        assertEquals(ACTIVE, swap.state(inventory));
        inventory.setStack(3, ItemStack.EMPTY);
        assertEquals(ACTIVE, swap.state(inventory));
        inventory.setStack(3, sword);
        inventory.setStack(14, mace);
        assertEquals(RESTORED, swap.state(inventory));
        inventory.setStack(14, sword);
        inventory.setStack(3, mace);
        mace.set(DataComponentTypes.CUSTOM_NAME, Text.literal("different"));
        assertEquals(CHANGED, swap.state(inventory));
        inventory.setStack(14, ItemStack.EMPTY);
        assertEquals(CHANGED, swap.state(inventory));
    }

    @Test
    void weaponSearchExcludesTheSelectedSlotAndMainStorageForShieldFollowUp() {
        inventory.setStack(0, new ItemStack(Items.MACE));
        inventory.setStack(3, new ItemStack(Items.MACE));
        inventory.setStack(9, new ItemStack(Items.MACE));
        assertEquals(3, WeaponScanner.findMace(inventory, 2));
        assertEquals(0, WeaponScanner.findMace(inventory, 3));
        inventory.setStack(0, ItemStack.EMPTY);
        assertEquals(-1, WeaponScanner.findMace(inventory, 3));
        assertEquals(2, WeaponScanner.findEmptyHotbarSlot(inventory, 3));
    }

    @Test
    void returnFireworksDoesNotOverwriteReusedSourceOrSelectedSlot() {
        var original = new ItemStack(Items.SHIELD);
        var rocket = new ItemStack(Items.FIREWORK_ROCKET, 5);
        inventory.setStack(10, original.copy());
        assertEquals(10, GlideFirework.pickRestoreTarget(handler, inventory, rocket, 10, original));
        inventory.setStack(10, new ItemStack(Items.APPLE));
        assertEquals(9, GlideFirework.pickRestoreTarget(handler, inventory, rocket, 10, original));
        for (int i = 1; i < 36; i++) {
            inventory.setStack(i, new ItemStack(Items.STONE));
        }
        assertEquals(-1, GlideFirework.pickRestoreTarget(handler, inventory, rocket, 10, original));
        inventory.setStack(1, ItemStack.EMPTY);
        assertEquals(37, GlideFirework.pickRestoreTarget(handler, inventory, rocket, 10, original));
    }
}
