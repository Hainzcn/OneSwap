package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.entity.EntityEquipment;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static com.oneswap.core.OffhandState.Need.*;
import static com.oneswap.core.OffhandState.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class OffhandStateTest {
    private static final int HAND = PlayerInventory.OFF_HAND_SLOT;
    private final OffhandState state = new OffhandState();
    private final PlayerInventory inv = new PlayerInventory(null, new EntityEquipment());
    private int clicks;
    private int samples;
    private long now;

    @BeforeAll
    static void boot() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    private boolean swap(int index) {
        assertNotEquals(inv.getSelectedSlot(), index);
        clicks++;
        var held = inv.getStack(HAND);
        inv.setStack(HAND, inv.getStack(index));
        inv.setStack(index, held);
        return true;
    }

    private OffhandState.Result step(OffhandState.Need need, boolean busy) {
        now += 50_000_000;
        return state.tick(inv, need, busy, now, () -> { samples++; return 50; }, this::swap);
    }

    @Test
    void fullInventoryRocketThenTotemOnlyReturnsVerifiedItems() {
        for (int i = 0; i < 36; i++) inv.setStack(i, new ItemStack(Items.STONE, 64));
        inv.setStack(11, new ItemStack(Items.FIREWORK_ROCKET, 2));
        inv.setStack(12, new ItemStack(Items.TOTEM_OF_UNDYING));
        inv.setStack(HAND, new ItemStack(Items.SHIELD));
        assertEquals(READY, step(FIREWORK, false));
        inv.getStack(HAND).decrement(1);
        state.consumed(FIREWORK);
        assertEquals(WAIT, step(TOTEM, false));
        assertEquals(WAIT, step(TOTEM, false));
        assertTrue(inv.getStack(11).isOf(Items.FIREWORK_ROCKET));
        assertEquals(1, inv.getStack(11).getCount());
        for (int i = 0; i < 6; i++) step(TOTEM, false);
        assertEquals(TOTEM, state.owner());
        assertEquals(1, samples);
        assertEquals(3, clicks);
        assertTrue(state.releaseFirework(inv, this::swap));
        assertTrue(inv.getStack(HAND).isOf(Items.TOTEM_OF_UNDYING));
        step(NONE, true);
        assertEquals(3, clicks);
        assertEquals(WAIT, step(NONE, false));
        assertTrue(inv.getStack(HAND).isOf(Items.SHIELD));
        assertTrue(inv.getStack(12).isOf(Items.TOTEM_OF_UNDYING));
        assertEquals(4, clicks);
    }

    @Test
    void manualSwapAndCorrectionsAbandonWithoutReplayingClicks() {
        inv.setStack(10, new ItemStack(Items.TOTEM_OF_UNDYING));
        assertEquals(WAIT, step(TOTEM, false));
        assertEquals(READY, step(TOTEM, false));
        inv.setStack(HAND, new ItemStack(Items.APPLE));
        inv.setStack(10, new ItemStack(Items.TOTEM_OF_UNDYING));
        assertEquals(CHANGED, step(TOTEM, false));
        for (int i = 0; i < 30; i++) step(TOTEM, false);
        assertEquals(1, clicks);
        assertEquals(NONE, state.owner());
        state.manual();
        assertEquals(WAIT, step(TOTEM, false));
        assertTrue(inv.getStack(HAND).isOf(Items.APPLE));
    }

    @Test
    void replacementStackKeepsTheOriginalSourceAndDetachReturnsOnce() {
        inv.setStack(12, new ItemStack(Items.FIREWORK_ROCKET));
        inv.setStack(13, new ItemStack(Items.FIREWORK_ROCKET, 12));
        inv.setStack(HAND, new ItemStack(Items.APPLE));
        step(FIREWORK, false);
        inv.setStack(HAND, ItemStack.EMPTY);
        state.consumed(FIREWORK);
        step(FIREWORK, false);
        step(FIREWORK, false);
        assertEquals(12, state.reserved());
        assertEquals(12, inv.getStack(HAND).getCount());
        assertTrue(state.releaseFirework(inv, this::swap));
        assertTrue(state.releaseFirework(inv, this::swap));
        assertEquals(3, clicks);
        assertTrue(inv.getStack(HAND).isOf(Items.APPLE));
        assertEquals(12, inv.getStack(12).getCount());
    }

    @Test
    void consumedTotemBecomesPermanentRefillAndIpnIsNeverOverwritten() {
        inv.setStack(12, new ItemStack(Items.TOTEM_OF_UNDYING));
        inv.setStack(13, new ItemStack(Items.TOTEM_OF_UNDYING));
        inv.setStack(HAND, new ItemStack(Items.SHIELD));
        step(TOTEM, false);
        step(TOTEM, false);
        inv.setStack(HAND, ItemStack.EMPTY);
        state.consumed(TOTEM);
        assertEquals(READY, step(REFILL, false));
        assertEquals(NONE, state.owner());
        assertTrue(inv.getStack(12).isOf(Items.SHIELD));
        assertTrue(inv.getStack(HAND).isOf(Items.TOTEM_OF_UNDYING));
        assertEquals(2, clicks);
        step(NONE, false);
        step(NONE, false);
        inv.setStack(14, new ItemStack(Items.FIREWORK_ROCKET, 4));
        step(FIREWORK, false);
        inv.setStack(14, new ItemStack(Items.STONE));
        assertFalse(state.releaseFirework(inv, this::swap));
        assertEquals(3, clicks);
    }

    @Test
    void stableShieldWaitsForFreeSlotsAndMissingTotemNeverDisarmsIt() {
        inv.setStack(21, new ItemStack(Items.SHIELD));
        for (int i = 0; i < 6; i++) step(SHIELD, true);
        assertEquals(0, clicks);
        step(SHIELD, false);
        step(NONE, false);
        for (int i = 0; i < 6; i++) step(SHIELD, false);
        assertEquals(1, clicks);
        assertEquals(2, samples);
        inv.getStack(HAND).setDamage(8);
        assertEquals(WAIT, step(TOTEM, false));
        assertEquals(MISSING, step(TOTEM, false));
        assertTrue(inv.getStack(HAND).isOf(Items.SHIELD));
        assertEquals(1, clicks);
        step(NONE, true);
        step(NONE, false);
        assertEquals(8, inv.getStack(21).getDamage());
    }

    @Test
    void fireworkConsumptionMayArriveAfterTheUseAndOnlyOneItemIsAccepted() {
        inv.setStack(10, new ItemStack(Items.FIREWORK_ROCKET, 5));
        inv.setStack(HAND, new ItemStack(Items.APPLE));
        step(FIREWORK, false);
        state.consumed(FIREWORK);
        for (int i = 0; i < 4; i++) assertEquals(READY, step(FIREWORK, false));
        inv.getStack(HAND).decrement(1);
        assertEquals(READY, step(FIREWORK, false));
        assertTrue(state.releaseFirework(inv, this::swap));
        assertEquals(4, inv.getStack(10).getCount());
        assertTrue(inv.getStack(HAND).isOf(Items.APPLE));
        step(NONE, false);
        step(NONE, false);
        step(FIREWORK, false);
        state.consumed(FIREWORK);
        inv.getStack(HAND).decrement(2);
        assertEquals(CHANGED, step(FIREWORK, false));
        assertEquals(3, clicks);
    }

    @Test
    void emptyHandWithoutActivationIsACorrection() {
        inv.setStack(10, new ItemStack(Items.TOTEM_OF_UNDYING));
        inv.setStack(11, new ItemStack(Items.TOTEM_OF_UNDYING));
        step(TOTEM, false);
        step(TOTEM, false);
        inv.setStack(HAND, ItemStack.EMPTY);
        assertEquals(CHANGED, step(TOTEM, false));
        for (int i = 0; i < 20; i++) step(TOTEM, false);
        assertEquals(1, clicks);
    }

    @Test
    void dangerUsesHysteresisAndExplicitRequestsKeepTheirOriginalModes() {
        var d = new OffhandCoordinator.Danger();
        var c = OneSwapConfig.defaults();
        assertEquals(NONE, d.choose(c, 1, 1, true, true, NONE, true, false));
        assertEquals(FIREWORK, d.choose(c, 2, 1, true, true, FIREWORK, true, false));
        assertEquals(REFILL, d.choose(c, 3, 1, true, true, REFILL, true, false));
        c.smartOffhand = c.cheatsEnabled = true;
        assertEquals(SHIELD, d.choose(c, 4, 2, false, false, FIREWORK, false, true));
        assertEquals(REFILL, d.choose(c, 4, 2, false, true, REFILL, true, false));
        for (double hp : new double[]{8, 9, 8, 13}) {
            assertEquals(TOTEM, d.choose(c, 5, hp, false, false, FIREWORK, true, false));
        }
        assertEquals(SHIELD, d.choose(c, 6, 14, false, true, NONE, true, false));
        assertEquals(FIREWORK, d.choose(c, 7, 16, false, true, FIREWORK, true, false));
        assertEquals(TOTEM, d.choose(c, 8, 20, true, true, FIREWORK, true, false));
        assertEquals(NONE, d.choose(c, 15, 20, false, false, NONE, true, false));
    }

    @Test
    void unconfirmedTotemConsumptionSuspendsReturnEvenWhenAutoRefillIsOff() {
        inv.setStack(HAND, new ItemStack(Items.SHIELD));
        inv.setStack(11, new ItemStack(Items.TOTEM_OF_UNDYING));
        step(TOTEM, false);
        step(TOTEM, false);
        state.consumed(TOTEM);
        for (int i = 0; i < 5; i++) assertEquals(WAIT, step(NONE, false));
        assertTrue(state.activating());
        assertTrue(state.protects(11));
        inv.setStack(HAND, ItemStack.EMPTY);
        assertEquals(READY, step(NONE, false));
        assertFalse(state.activating());
        assertFalse(state.protects(11));
        assertTrue(inv.getStack(11).isOf(Items.SHIELD));
        assertEquals(1, clicks);
    }

    @Test
    void wornShieldStaysInItsLoanAndBothRocketSourcesAreProtectedWhileSettling() {
        inv.setStack(HAND, new ItemStack(Items.APPLE));
        inv.setStack(12, new ItemStack(Items.SHIELD));
        inv.setStack(13, new ItemStack(Items.SHIELD));
        for (int i = 0; i < 3; i++) step(SHIELD, false);
        inv.getStack(HAND).setDamage(inv.getStack(HAND).getMaxDamage() - 1);
        for (int i = 0; i < 4; i++) assertEquals(READY, step(SHIELD, false));
        assertEquals(1, clicks);
        step(NONE, false);
        assertTrue(inv.getStack(HAND).isOf(Items.APPLE));
        step(NONE, false);
        step(NONE, false);
        assertFalse(state.protects(-1));
        assertFalse(state.protects(12));
        inv.setStack(12, new ItemStack(Items.FIREWORK_ROCKET));
        inv.setStack(13, new ItemStack(Items.FIREWORK_ROCKET, 2));
        assertEquals(READY, step(FIREWORK, false));
        state.consumed(FIREWORK);
        inv.setStack(HAND, ItemStack.EMPTY);
        step(FIREWORK, false);
        assertEquals(READY, step(FIREWORK, false));
        assertTrue(state.protects(12));
        assertTrue(state.protects(13));
        step(FIREWORK, false);
        step(FIREWORK, false);
        assertTrue(state.protects(12));
        assertFalse(state.protects(13));
        assertEquals(4, clicks);
    }
}
