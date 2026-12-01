package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.MinecraftClientAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.FireworksComponent;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/** 烟花助推、滑翔护航与临时副手换位。 */
public final class GlideFirework {
    private static final GlideFirework INSTANCE = new GlideFirework();
    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");
    private static final int BOOST_HOLD_TICKS = 8;
    private static final int USE_INTERVAL_TICKS = 4;
    private static final int BOOST_TIMEOUT_TICKS = 200;
    private static final int RESTORE_MAX_ATTEMPTS = 40;
    private static final int RESTORE_WAIT_TICKS = 600;
    private static final int RESTORE_SETTLE_TICKS = 4;

    private enum Trigger {
        USE_KEY, ELYTRA_KEY
    }

    private enum Phase {
        BOOST, GLIDE
    }

    private static final class Session {
        final Trigger trigger;
        Phase phase;
        int boostTicks;
        int useCooldown;
        int glideRetryCooldown;
        long nextFireNanos = System.nanoTime();

        Session(Trigger trigger, Phase phase) {
            this.trigger = trigger;
            this.phase = phase;
        }
    }

    private static final class OffhandReturn {
        final int sourceIndex;
        final ItemStack original;
        int attempts;
        int waitTicks;
        int settleTicks;
        ItemStack expectedOffhand;

        OffhandReturn(int sourceIndex, ItemStack original) {
            this.sourceIndex = sourceIndex;
            this.original = original;
        }
    }

    private ClientPlayerEntity activePlayer;
    private ClientWorld activeWorld;
    private Session session;
    private OffhandReturn offhandReturn;
    private boolean firing;
    private boolean boostConsumed;
    private int elytraHeldTicks;

    private GlideFirework() {
    }

    public static GlideFirework getInstance() {
        return INSTANCE;
    }

    public void setElytraHeld(MinecraftClient mc, boolean held) {
        updateContext(mc);
        if (held) {
            elytraHeldTicks = Math.min(elytraHeldTicks + 1, BOOST_HOLD_TICKS);
        } else {
            elytraHeldTicks = 0;
            boostConsumed = false;
        }
    }

    /** 右键烟花优先权也用于判断长矛预备是否需要归还主手。 */
    static boolean reservesUseKey(ClientPlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        return cfg.enabled && cfg.glideFirework && wearsElytra(player);
    }

    boolean isFiring() {
        return firing;
    }

    boolean onRightClick(MinecraftClient mc, ClientPlayerEntity player) {
        updateContext(mc);
        return session != null || start(mc, player, Trigger.USE_KEY);
    }

    public void onClientTick(MinecraftClient mc) {
        ClientPlayerEntity player = mc.world == null ? null : mc.player;
        updateContext(mc);
        if (player == null || !player.isAlive()) {
            return;
        }

        OneSwapConfig cfg = OneSwapConfig.get();
        if (session == null && cfg.enabled && cfg.glideBoost && !boostConsumed
                && elytraHeldTicks >= BOOST_HOLD_TICKS && wearsElytra(player)
                && start(mc, player, Trigger.ELYTRA_KEY)) {
            boostConsumed = true;
        }

        if (session != null) {
            if (wantsToContinue(mc, player, cfg, session)) {
                if (session.phase == Phase.BOOST) {
                    tickBoost(mc, player, session);
                } else if (player.isGliding()) {
                    tickFlight(mc, player, session);
                } else {
                    session = null;
                }
            } else {
                session = null;
            }
        }
        if (session == null && offhandReturn != null) {
            restore(mc, player, offhandReturn);
        }
    }

    public void reset() {
        activePlayer = null;
        activeWorld = null;
        session = null;
        offhandReturn = null;
        firing = false;
        boostConsumed = false;
        elytraHeldTicks = 0;
    }

    private void updateContext(MinecraftClient mc) {
        if (activePlayer != mc.player || activeWorld != mc.world) {
            reset();
            activePlayer = mc.player;
            activeWorld = mc.world;
        }
    }

    private boolean start(MinecraftClient mc, ClientPlayerEntity player, Trigger trigger) {
        if (mc.currentScreen != null || mc.interactionManager == null || !player.isAlive()
                || player.isSpectator() || offhandReturn != null) {
            return false;
        }
        ItemStack offhand = player.getOffHandStack();
        if (!isFirework(offhand)) {
            ItemStack original = offhand.copy();
            int source = loadFirework(mc, player, -1);
            if (source < 0) {
                return false;
            }
            offhandReturn = new OffhandReturn(source, original);
        }
        session = new Session(trigger, player.isGliding() ? Phase.GLIDE : Phase.BOOST);
        return true;
    }

    private static boolean wearsElytra(ClientPlayerEntity player) {
        return player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA);
    }

    private boolean wantsToContinue(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg, Session active) {
        if (!cfg.enabled || mc.currentScreen != null || mc.interactionManager == null || !wearsElytra(player)) {
            return false;
        }
        return switch (active.trigger) {
            case USE_KEY -> cfg.glideFirework && mc.options.useKey.isPressed()
                    && WeaponScanner.kindOf(player.getMainHandStack()).isSwordOrAxe();
            case ELYTRA_KEY -> cfg.glideBoost && elytraHeldTicks > 0
                    && (active.phase != Phase.BOOST || active.boostTicks < BOOST_TIMEOUT_TICKS);
        };
    }

    private void tickBoost(MinecraftClient mc, ClientPlayerEntity player, Session active) {
        active.boostTicks++;
        if (!player.isGliding()) {
            if (active.useCooldown == 0 || --active.useCooldown == 0) {
                if (!ensureFirework(mc, player)) {
                    session = null;
                    return;
                }
                useOffhand(mc, player);
                active.useCooldown = USE_INTERVAL_TICKS;
            }
            return;
        }
        if (active.glideRetryCooldown > 0) {
            active.glideRetryCooldown--;
            return;
        }
        if (!ensureFirework(mc, player)) {
            session = null;
            return;
        }
        int flight = flightDuration(player.getOffHandStack());
        if (!useOffhand(mc, player)) {
            active.glideRetryCooldown = USE_INTERVAL_TICKS;
            return;
        }
        active.phase = Phase.GLIDE;
        active.nextFireNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(flight);
    }

    private void tickFlight(MinecraftClient mc, ClientPlayerEntity player, Session active) {
        long now = System.nanoTime();
        if (now - active.nextFireNanos < 0 || !ensureFirework(mc, player)) {
            return;
        }
        int flight = flightDuration(player.getOffHandStack());
        if (active.trigger == Trigger.ELYTRA_KEY) {
            if (!useOffhand(mc, player)) {
                active.nextFireNanos = now + TimeUnit.MILLISECONDS.toNanos(200);
                return;
            }
        } else {
            // 保留原版右键的完整交互路径。重入时由输入分派直接放行。
            firing = true;
            try {
                ((MinecraftClientAccessor) mc).oneswap$doItemUse();
            } finally {
                firing = false;
            }
        }
        active.nextFireNanos = now + TimeUnit.SECONDS.toNanos(flight);
    }

    private static boolean useOffhand(MinecraftClient mc, ClientPlayerEntity player) {
        ActionResult result = mc.interactionManager.interactItem(player, Hand.OFF_HAND);
        if (result.isAccepted()) {
            player.swingHand(Hand.OFF_HAND);
        }
        return result.isAccepted();
    }

    private boolean ensureFirework(MinecraftClient mc, ClientPlayerEntity player) {
        return isFirework(player.getOffHandStack())
                || loadFirework(mc, player, offhandReturn == null ? -1 : offhandReturn.sourceIndex) >= 0;
    }

    private static int loadFirework(MinecraftClient mc, ClientPlayerEntity player, int stashIndex) {
        PlayerScreenHandler handler = player.playerScreenHandler;
        if (player.currentScreenHandler != handler) {
            return -1;
        }
        PlayerInventory inventory = player.getInventory();
        int selected = inventory.getSelectedSlot();
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            if (index != selected && index != stashIndex && isFirework(inventory.getStack(index))) {
                int slot = InventorySwapper.findScreenSlot(handler, inventory, index);
                return InventorySwapper.swapWithOffhand(mc, player, handler, slot) ? index : -1;
            }
        }
        return -1;
    }

    private void restore(MinecraftClient mc, ClientPlayerEntity player, OffhandReturn pending) {
        PlayerScreenHandler handler = player.playerScreenHandler;
        if (player.currentScreenHandler != handler) {
            return;
        }

        ItemStack offhand = player.getOffHandStack();
        if (pending.settleTicks > 0) {
            if (--pending.settleTicks > 0) {
                return;
            }
            if (ItemStack.areEqual(offhand, pending.expectedOffhand)) {
                offhandReturn = null;
                return;
            }
        }
        if ((!offhand.isEmpty() && !isFirework(offhand)) || (pending.original.isEmpty() && offhand.isEmpty())) {
            offhandReturn = null;
            return;
        }

        PlayerInventory inventory = player.getInventory();
        int target = pickRestoreTarget(handler, inventory, offhand, pending);
        if (target < 0) {
            if (++pending.waitTicks > RESTORE_WAIT_TICKS) {
                LOGGER.warn("[OneSwap] No room to restore the offhand swap; leaving the inventory as it is");
                offhandReturn = null;
            }
            return;
        }
        pending.waitTicks = 0;
        if (++pending.attempts > RESTORE_MAX_ATTEMPTS) {
            LOGGER.warn("[OneSwap] Could not restore the offhand swap after {} attempts", RESTORE_MAX_ATTEMPTS);
            offhandReturn = null;
            return;
        }
        ItemStack expected = handler.getSlot(target).getStack().copy();
        if (InventorySwapper.swapWithOffhand(mc, player, handler, target)) {
            // 留出时间观察服务端是否纠正本地换位。
            pending.expectedOffhand = expected;
            pending.settleTicks = RESTORE_SETTLE_TICKS;
        }
    }

    private static int pickRestoreTarget(PlayerScreenHandler handler, PlayerInventory inventory,
                                         ItemStack moving, OffhandReturn pending) {
        int stashSlot = InventorySwapper.findScreenSlot(handler, inventory, pending.sourceIndex);
        if (stashSlot >= 0) {
            ItemStack stored = handler.getSlot(stashSlot).getStack();
            if (stored.isEmpty() || ItemStack.areEqual(stored, pending.original)) {
                return stashSlot;
            }
        }
        int hotbarFallback = -1;
        for (int screenSlot = 0; screenSlot < handler.slots.size(); screenSlot++) {
            Slot slot = handler.getSlot(screenSlot);
            if (!InventorySwapper.isPlayerMainSlot(slot, inventory)
                    || slot.getIndex() == inventory.getSelectedSlot() || !slot.getStack().isEmpty()
                    || (!moving.isEmpty() && !slot.canInsert(moving))) {
                continue;
            }
            if (!PlayerInventory.isValidHotbarIndex(slot.getIndex())) {
                return screenSlot;
            }
            if (hotbarFallback < 0) {
                hotbarFallback = screenSlot;
            }
        }
        return hotbarFallback;
    }

    private static boolean isFirework(ItemStack stack) {
        return stack.isOf(Items.FIREWORK_ROCKET);
    }

    private static int flightDuration(ItemStack stack) {
        FireworksComponent fireworks = stack.get(DataComponentTypes.FIREWORKS);
        return fireworks == null ? 1 : Math.max(1, fireworks.flightDuration());
    }
}
