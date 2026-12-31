package com.oneswap.core;

import com.oneswap.config.ActionTiming;
import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.MinecraftClientAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.FireworksComponent;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;

import java.util.concurrent.TimeUnit;

/** 管理三种烟花护航的需求与点火时机，副手归属由 OffhandCoordinator 统一决定。 */
public final class GlideFirework {
    private static final GlideFirework INSTANCE = new GlideFirework();
    private static final int USE_INTERVAL_TICKS = 4;
    private static final int BOOST_TIMEOUT_TICKS = 200;
    private static final long GLIDE_REFIRE_RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(200);

    private enum Trigger {
        /** 手持剑/斧按住右键：滑翔中续发。 */
        USE_KEY,
        /** F 长按：从地面起跳时带一段离地保障，空中点火时松手即收，差别只在最短护航长。 */
        TAKEOFF,
        /** 原版疾跑键：只在滑翔中生效，按住即续发。输入本身归原版，这里只读状态。 */
        SPRINT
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

    private Session session;
    private boolean firing;
    /** 起飞键是否仍按住；松开后由 {@link #minEscortTicks} 保住最后一段护航。 */
    private boolean takeoffHeld;
    /** 松开起飞键后还要续发的 tick 数：地面起跳取配置值，空中点火只有两三 tick。 */
    private int minEscortTicks;

    private GlideFirework() {
    }

    public static GlideFirework getInstance() {
        return INSTANCE;
    }

    /** 起飞流程专用：按键状态由 {@link TakeoffSequence} 每 tick 喂进来。 */
    void setTakeoffHeld(boolean held) {
        this.takeoffHeld = held;
    }

    /** 起飞流程专用：滑翔已经成立时才开始会话，直接进入续发阶段。 */
    boolean startTakeoff(MinecraftClient mc, ClientPlayerEntity player, boolean held, int escortTicks) {
        if (!start(mc, player, Trigger.TAKEOFF)) {
            return false;
        }
        this.takeoffHeld = held;
        this.minEscortTicks = Math.max(0, escortTicks);
        return true;
    }

    /** 是否已经有会话在跑（起飞流程据此判断收尾）。 */
    boolean isActive() {
        return session != null;
    }

    /** 右键烟花优先权也用于判断长矛预备是否需要归还主手。 */
    static boolean reservesUseKey(ClientPlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        return cfg.enabled && cfg.glideFirework && ElytraSwapper.wears(player)
                && OffhandCoordinator.allowsFirework(player, cfg);
    }

    boolean isFiring() {
        return firing;
    }

    boolean onRightClick(MinecraftClient mc, ClientPlayerEntity player) {
        return session != null || start(mc, player, Trigger.USE_KEY);
    }

    void stop() {
        session = null;
    }

    boolean requested(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg) {
        if (!OffhandCoordinator.allowsFirework(player, cfg)) {
            stop();
            return false;
        }
        if (session != null && session.trigger == Trigger.TAKEOFF && !takeoffHeld && minEscortTicks > 0) {
            minEscortTicks--;
        }
        if (session == null && cfg.enabled && cfg.glideFirework && player.isGliding() && mc.options.sprintKey.isPressed()) {
            start(mc, player, Trigger.SPRINT);
        }
        if (session != null && (!wantsToContinue(mc, player, cfg, session)
                || session.phase == Phase.GLIDE && !player.isGliding())) stop();
        return session != null;
    }

    void fire(MinecraftClient mc, ClientPlayerEntity player) {
        if (session == null || !isFirework(player.getOffHandStack())) return;
        if (session.phase == Phase.BOOST) tickBoost(mc, player, session);
        else tickFlight(mc, player, session);
    }

    public void reset() {
        session = null;
        firing = false;
        takeoffHeld = false;
        minEscortTicks = 0;
    }

    private boolean start(MinecraftClient mc, ClientPlayerEntity player, Trigger trigger) {
        if (mc.currentScreen != null || mc.interactionManager == null || !player.isAlive()
                || player.isSpectator() || !hasFirework(player)) return false;
        session = new Session(trigger, player.isGliding() ? Phase.GLIDE : Phase.BOOST);
        return true;
    }

    private boolean wantsToContinue(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg, Session active) {
        if (!cfg.enabled || mc.currentScreen != null || mc.interactionManager == null
                || !ElytraSwapper.wears(player)) {
            return false;
        }
        return switch (active.trigger) {
            case USE_KEY -> cfg.glideFirework && mc.options.useKey.isPressed()
                    && WeaponScanner.kindOf(player.getMainHandStack()).isSwordOrAxe();
            case TAKEOFF -> cfg.glideBoost && (takeoffHeld || minEscortTicks > 0)
                    && (active.phase != Phase.BOOST || active.boostTicks < BOOST_TIMEOUT_TICKS);
            case SPRINT -> cfg.glideFirework && mc.options.sprintKey.isPressed();
        };
    }

    private void tickBoost(MinecraftClient mc, ClientPlayerEntity player, Session active) {
        active.boostTicks++;
        if (!player.isGliding()) {
            if (active.useCooldown > 0 && --active.useCooldown > 0) {
                return;
            }
            useOffhand(mc, player);
            active.useCooldown = USE_INTERVAL_TICKS;
            return;
        }
        if (active.glideRetryCooldown > 0) {
            active.glideRetryCooldown--;
            return;
        }
        int flight = flightDuration(player.getOffHandStack());
        if (!useOffhand(mc, player)) {
            active.glideRetryCooldown = USE_INTERVAL_TICKS;
            return;
        }
        active.phase = Phase.GLIDE;
        active.nextFireNanos = nextFireTime(flight);
    }

    private void tickFlight(MinecraftClient mc, ClientPlayerEntity player, Session active) {
        long now = System.nanoTime();
        if (now - active.nextFireNanos < 0) {
            return;
        }
        int flight = flightDuration(player.getOffHandStack());
        switch (active.trigger) {
            case USE_KEY -> {
                // 保留原版右键的完整交互路径。重入时由输入分派直接放行
                firing = true;
                try {
                    ((MinecraftClientAccessor) mc).oneswap$doItemUse();
                } finally {
                    firing = false;
                }
            }
            // 起飞与疾跑都没有原版交互可借，直接走副手使用
            case TAKEOFF, SPRINT -> {
                if (!useOffhand(mc, player)) {
                    active.nextFireNanos = now + GLIDE_REFIRE_RETRY_NANOS;
                    return;
                }
            }
        }
        active.nextFireNanos = nextFireTime(flight);
    }

    private static long nextFireTime(int seconds) {
        int extra = ActionTiming.UTILITY.sampleMs(OneSwapConfig.get());
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds) + TimeUnit.MILLISECONDS.toNanos(extra);
    }

    private static boolean useOffhand(MinecraftClient mc, ClientPlayerEntity player) {
        ActionResult result = mc.interactionManager.interactItem(player, Hand.OFF_HAND);
        if (result.isAccepted()) {
            player.swingHand(Hand.OFF_HAND);
        }
        return result.isAccepted();
    }

    /** 护航只借用副手或未选中的物品栏，不改动当前主手。 */
    static boolean hasFirework(ClientPlayerEntity player) {
        if (isFirework(player.getOffHandStack())) {
            return true;
        }
        PlayerInventory inventory = player.getInventory();
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            if (index != inventory.getSelectedSlot() && isFirework(inventory.getStack(index))) {
                return true;
            }
        }
        return false;
    }

    static boolean isFirework(ItemStack stack) {
        return stack.isOf(Items.FIREWORK_ROCKET);
    }

    private static int flightDuration(ItemStack stack) {
        FireworksComponent fireworks = stack.get(DataComponentTypes.FIREWORKS);
        return fireworks == null ? 1 : Math.max(1, fireworks.flightDuration());
    }
}
