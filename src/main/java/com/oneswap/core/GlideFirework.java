package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.MinecraftClientAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.FireworksComponent;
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
    private static final int USE_INTERVAL_TICKS = 4;
    private static final int BOOST_TIMEOUT_TICKS = 200;
    private static final int RESTORE_MAX_ATTEMPTS = 40;
    private static final int RESTORE_WAIT_TICKS = 600;
    private static final int RESTORE_SETTLE_TICKS = 4;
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
        updateContext(mc);
        if (!start(mc, player, Trigger.TAKEOFF)) {
            return false;
        }
        this.takeoffHeld = held;
        this.minEscortTicks = Math.max(0, escortTicks);
        // 展翼那一 tick 就出手：不把第一发留给下一次续发轮询，否则顶点处会空掉一 tick
        if (session.phase == Phase.GLIDE) {
            tickFlight(mc, player, session);
        }
        return true;
    }

    /** 是否已经有会话在跑（起飞流程据此判断收尾）。 */
    boolean isActive() {
        return session != null;
    }

    /** 右键烟花优先权也用于判断长矛预备是否需要归还主手。 */
    static boolean reservesUseKey(ClientPlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        return cfg.enabled && cfg.glideFirework && ElytraSwapper.wears(player);
    }

    boolean isFiring() {
        return firing;
    }

    boolean onRightClick(MinecraftClient mc, ClientPlayerEntity player) {
        updateContext(mc);
        return session != null || start(mc, player, Trigger.USE_KEY);
    }

    /**
     * 立刻结束会话并把借用的副手还回去。
     *
     * <p>脱鞘翅前必须先把副手还清：烟花是从主背包某一格换进副手的，副手原本为空时那一格
     * 此刻也空着，而胸甲槽的落点正是「主背包第一个空格」。先脱再还，鞘翅会占掉那一格。
     * 归还失败时不强行处理，保留待还状态交给 {@link #onClientTick} 重试。</p>
     */
    void returnOffhandNow(MinecraftClient mc) {
        updateContext(mc);
        session = null;
        ClientPlayerEntity player = mc.player;
        if (player == null || offhandReturn == null) {
            return;
        }
        restore(mc, player, offhandReturn);
    }

    public void onClientTick(MinecraftClient mc) {
        updateContext(mc);
        ClientPlayerEntity player = mc.player;
        if (mc.world == null || player == null || !player.isAlive()) {
            return;
        }

        OneSwapConfig cfg = OneSwapConfig.get();
        // 点按起飞：松开后还得把承诺的那一段飞完。按住时不计时，由按键本身说了算
        if (session != null && session.trigger == Trigger.TAKEOFF && !takeoffHeld && minEscortTicks > 0) {
            minEscortTicks--;
        }

        startFromSprint(mc, player, cfg);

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
        takeoffHeld = false;
        minEscortTicks = 0;
    }

    private void updateContext(MinecraftClient mc) {
        if (activePlayer != mc.player || activeWorld != mc.world) {
            reset();
            activePlayer = mc.player;
            activeWorld = mc.world;
        }
    }

    /**
     * 疾跑键入队：只在滑翔中成立。
     *
     * <p>疾跑键归原版输入，这里只读状态，不消费、不改写，地面与空中的疾跑仍按原版走。</p>
     */
    private void startFromSprint(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg) {
        if (session != null || offhandReturn != null || !cfg.enabled || !cfg.glideFirework
                || !player.isGliding() || !mc.options.sprintKey.isPressed()) {
            return;
        }
        start(mc, player, Trigger.SPRINT);
    }

    private boolean start(MinecraftClient mc, ClientPlayerEntity player, Trigger trigger) {
        if (mc.currentScreen != null || mc.interactionManager == null || !player.isAlive()
                || player.isSpectator() || offhandReturn != null) {
            return false;
        }
        ItemStack offhand = player.getOffHandStack();
        if (!isFirework(offhand)) {
            // 先留副本：换进来的烟花会占住副手，原来那件随后被挪进来源槽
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

    private boolean wantsToContinue(MinecraftClient mc, ClientPlayerEntity player, OneSwapConfig cfg, Session active) {
        if (!cfg.enabled || mc.currentScreen != null || mc.interactionManager == null
                || !ElytraSwapper.wears(player)) {
            return false;
        }
        return switch (active.trigger) {
            case USE_KEY -> cfg.glideFirework && mc.options.useKey.isPressed()
                    && WeaponScanner.kindOf(player.getMainHandStack()).isSwordOrAxe();
            // 按住就一直续发；松开后只再多飞 minEscortTicks 个 tick，随后立刻还副手
            case TAKEOFF -> cfg.glideBoost && (takeoffHeld || minEscortTicks > 0)
                    && (active.phase != Phase.BOOST || active.boostTicks < BOOST_TIMEOUT_TICKS);
            // 松开疾跑键或落地就收尾；落地由 {@link #onClientTick} 的阶段分支处理
            case SPRINT -> cfg.glideFirework && mc.options.sprintKey.isPressed();
        };
    }

    private void tickBoost(MinecraftClient mc, ClientPlayerEntity player, Session active) {
        active.boostTicks++;
        if (!player.isGliding()) {
            if (active.useCooldown > 0 && --active.useCooldown > 0) {
                return;
            }
            if (!ensureFirework(mc, player)) {
                session = null;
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
        int stash = offhandReturn == null ? -1 : offhandReturn.sourceIndex;
        return isFirework(player.getOffHandStack()) || loadFirework(mc, player, stash) >= 0;
    }

    /** 从主背包换一组烟花到副手，返回来源索引；找不到或换不成返回 -1。 */
    private static int loadFirework(MinecraftClient mc, ClientPlayerEntity player, int stashIndex) {
        PlayerScreenHandler handler = player.playerScreenHandler;
        if (player.currentScreenHandler != handler) {
            return -1;
        }
        PlayerInventory inventory = player.getInventory();
        int selected = inventory.getSelectedSlot();
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            if (index == selected || index == stashIndex || !isFirework(inventory.getStack(index))) {
                continue;
            }
            int slot = SlotLookup.screenSlot(handler, inventory, index);
            return InventorySwapper.swapWithOffhand(mc, player, handler, slot) ? index : -1;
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

        int target = pickRestoreTarget(handler, player.getInventory(), offhand, pending);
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
            // 留出时间观察服务端是否纠正本地换位
            pending.expectedOffhand = expected;
            pending.settleTicks = RESTORE_SETTLE_TICKS;
        }
    }

    private static int pickRestoreTarget(PlayerScreenHandler handler, PlayerInventory inventory,
                                         ItemStack moving, OffhandReturn pending) {
        int stashSlot = SlotLookup.screenSlot(handler, inventory, pending.sourceIndex);
        if (stashSlot >= 0) {
            ItemStack stored = handler.getSlot(stashSlot).getStack();
            if (stored.isEmpty() || ItemStack.areEqual(stored, pending.original)) {
                return stashSlot;
            }
        }
        int hotbarFallback = -1;
        for (int screenSlot = 0; screenSlot < handler.slots.size(); screenSlot++) {
            Slot slot = handler.getSlot(screenSlot);
            if (!SlotLookup.isMainSlot(slot, inventory)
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

    /** 副手或主背包里还有没有烟花。只用来决定要不要提示，不参与能否起飞。 */
    static boolean hasFirework(ClientPlayerEntity player) {
        if (isFirework(player.getOffHandStack())) {
            return true;
        }
        PlayerInventory inventory = player.getInventory();
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            if (isFirework(inventory.getStack(index))) {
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
