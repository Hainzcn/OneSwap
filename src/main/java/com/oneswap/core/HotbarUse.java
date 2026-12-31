package com.oneswap.core;

import com.oneswap.config.ActionTiming;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.UseCooldownComponent;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.Vec3d;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 统一快捷栏物品的可用性、选槽、原版交互与恢复。 */
public final class HotbarUse {
    /** 同一物品两次发包的最小间隔，避免服务端冷却同步到达前重复发送。 */
    private static final long MIN_INTERVAL_NANOS = 200_000_000L;

    public enum Return { KEEP, NOW, TIMED }

    public enum Result { USED, NO_ITEM, BLOCKED }

    /** 偏航角为空时沿用玩家视角。 */
    public record Aim(Float yaw, float pitch) {
        public Aim {
            if (yaw != null && !Float.isFinite(yaw) || !Float.isFinite(pitch) || Math.abs(pitch) > 90) {
                throw new IllegalArgumentException("Invalid aim");
            }
        }

        public static Aim toward(Vec3d direction) {
            float yaw = (float) -Math.toDegrees(Math.atan2(direction.x, direction.z));
            float pitch = (float) -Math.toDegrees(Math.atan2(direction.y, direction.horizontalLength()));
            return new Aim(yaw, pitch);
        }

        public static Aim pitch(float pitch) {
            return new Aim(null, pitch);
        }
    }

    private static final Map<Item, Long> lastUse = new IdentityHashMap<>();
    private static boolean used;

    public static void beginTick() {
        used = false;
    }

    static boolean usedThisTick() {
        return used;
    }

    public static void onItemUse(MinecraftClient mc, Item item) {
        if (OneSwapConfig.get().enabled && (item == Items.ENDER_PEARL || item == Items.WIND_CHARGE || item == Items.WATER_BUCKET)) {
            recordUse(item);
            PearlTracker.onUse(mc, item);
        }
    }

    private static void recordUse(Item item) {
        lastUse.put(item, System.nanoTime());
        used = true;
    }

    private HotbarUse() {
    }

    public static boolean canUse(MinecraftClient mc, Item target) {
        return resolve(mc, target).accepted();
    }

    /**
     * 目标物品当前的使用冷却剩余（tick），未在冷却中为 0，缺少物品为 -1。
     *
     * <p>剩余量由 {@code getCooldownProgress} 的比例乘以组件里的总时长还原，精度受浮点比例限制，
     * 只用于挑时机，不能代替 {@link #perform} 的冷却判断。客户端 {@code ItemCooldownManager}
     * 的计数值在玩家 tick 中递增，同一 tick 头部与末尾读到的值相差一，调用方按采样点自行补偿。</p>
     */
    public static int cooldownTicks(MinecraftClient mc, Item target) {
        ClientPlayerEntity player = mc.player;
        if (player == null) {
            return -1;
        }
        PlayerInventory inventory = player.getInventory();
        int slot = findSlot(inventory, inventory.getSelectedSlot(), target);
        if (slot < 0) {
            return -1;
        }
        ItemStack stack = inventory.getStack(slot);
        UseCooldownComponent cooldown = stack.get(DataComponentTypes.USE_COOLDOWN);
        if (cooldown == null) {
            return 0;
        }
        int total = cooldown.getCooldownTicks();
        if (total <= 0) {
            return 0;
        }
        float progress = player.getItemCooldownManager().getCooldownProgress(stack, 0.0f);
        return Math.round(progress * total);
    }

    static Result perform(MinecraftClient mc, Item target, Aim aim, Return returnSlot) {
        if (aim != null && !OneSwapConfig.get().cheatsActive()) {
            return Result.BLOCKED;
        }
        return execute(mc, target, returnSlot, () -> CombatInteraction.use(mc, mc.player, aim));
    }

    static Result place(MinecraftClient mc, Item target, BlockHitResult hit) {
        if (!OneSwapConfig.get().cheatsActive()) {
            return Result.BLOCKED;
        }
        Result result = execute(mc, target, Return.NOW, () -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit));
        if (result == Result.USED) {
            recordUse(target);
        }
        return result;
    }

    private static Result execute(MinecraftClient mc, Item target, Return returnSlot, Supplier<ActionResult> use) {
        Plan plan = resolve(mc, target);
        if (!plan.accepted()) {
            return plan.failure();
        }

        ClientPlayerEntity player = mc.player;
        int slot = plan.slot();
        ReturnScheduler.finish(mc);
        int current = player.getInventory().getSelectedSlot();
        if (slot != current && !SlotSwitcher.switchTo(mc, player, slot)) {
            return Result.BLOCKED;
        }

        boolean accepted = false;
        try {
            accepted = use.get().isAccepted();
            if (!accepted) {
                return Result.BLOCKED;
            }
            player.swingHand(Hand.MAIN_HAND);
            return Result.USED;
        } finally {
            if (!accepted || returnSlot != Return.KEEP) {
                ActionTiming timing = accepted && returnSlot == Return.TIMED ? ActionTiming.UTILITY : ActionTiming.IMMEDIATE;
                ReturnScheduler.restore(mc, timing, slot, current);
            }
        }
    }

    public static void reset() {
        lastUse.clear();
        used = false;
    }

    private record Plan(int slot, Result failure) {
        static Plan accept(int slot) {
            return new Plan(slot, null);
        }

        static Plan refuse(Result failure) {
            return new Plan(-1, failure);
        }

        boolean accepted() {
            return failure == null;
        }
    }

    private static Plan resolve(MinecraftClient mc, Item target) {
        ClientPlayerEntity player = mc.player;
        if (!OneSwapConfig.get().enabled || !inputFree(mc, player)) {
            return Plan.refuse(Result.BLOCKED);
        }
        PlayerInventory inventory = player.getInventory();
        int current = inventory.getSelectedSlot();
        int slot = findSlot(inventory, current, target);
        if (slot < 0) {
            return Plan.refuse(Result.NO_ITEM);
        }
        ItemStack stack = inventory.getStack(slot);
        if (player.getItemCooldownManager().isCoolingDown(stack) || withinRepeatInterval(stack)) {
            return Plan.refuse(Result.BLOCKED);
        }
        return Plan.accept(slot);
    }

    /** 输入是否归本模组使用：任何界面、正在使用物品或挖方块都另有所属。 */
    private static boolean inputFree(MinecraftClient mc, ClientPlayerEntity player) {
        if (player == null || mc.world == null || mc.interactionManager == null || mc.options == null) {
            return false;
        }
        return !player.isSpectator() && player.isAlive() && mc.currentScreen == null && !player.isUsingItem()
                && !mc.interactionManager.isBreakingBlock() && !SwapController.getInstance().holdsInventory();
    }

    /** 同一物品在 {@link #MIN_INTERVAL_NANOS} 内已经出去过一发，就不再发第二发。 */
    private static boolean withinRepeatInterval(ItemStack stack) {
        Long last = lastUse.get(stack.getItem());
        return last != null && System.nanoTime() - last < MIN_INTERVAL_NANOS;
    }

    /** 优先当前手持格，否则按槽位顺序查找目标物品。 */
    private static int findSlot(PlayerInventory inventory, int current, Item target) {
        if (inventory.getStack(current).isOf(target)) {
            return current;
        }
        for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
            if (!OffhandCoordinator.reserved(slot) && inventory.getStack(slot).isOf(target)) {
                return slot;
            }
        }
        return -1;
    }
}
