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
import net.minecraft.util.Hand;
import net.minecraft.util.math.Vec3d;

import java.util.IdentityHashMap;
import java.util.Map;

/** 统一快捷栏物品的可用性、选槽、原版交互与恢复。 */
public final class QuickThrow {
    public static final Item ENDER_PEARL = Items.ENDER_PEARL;
    public static final Item WIND_CHARGE = Items.WIND_CHARGE;

    /** 同一物品两次发包的最小间隔，避免服务端冷却同步到达前重复发送。 */
    private static final long MIN_INTERVAL_NANOS = 200_000_000L;

    public enum Return { KEEP, NOW, TIMED }

    /** 一次投掷的结果，调用方据此决定要不要给提示。 */
    public enum Result {
        /** 物品已经出手（交互包已发出，实体由服务端生成）。 */
        THROWN,
        /** 快捷栏里没有目标物品。 */
        NO_ITEM,
        /** 条件不满足（开着界面、正在使用物品、冷却中、重发间隔内……），静默忽略。 */
        BLOCKED
    }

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

    private QuickThrow() {
    }

    /**
     * 现在按下去能不能真的出手：与 {@link #perform} 同一套判定，只是不发包。
     *
     * <p>给「先做别的动作、再投掷」的入口用：确认这一发确定发得出去，再去做那个动作，
     * 否则会白跳一次、白抬头一次。</p>
     */
    public static boolean canThrow(MinecraftClient mc, Item target) {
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

    /** 前置条件通过后投掷；{@code returnSlot} 决定投完是否回到原来那一格。 */
    public static Result perform(MinecraftClient mc, Item target, Aim aim, Return returnSlot) {
        if (aim != null && !OneSwapConfig.get().cheatsActive()) {
            return Result.BLOCKED;
        }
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
            accepted = CombatInteraction.use(mc, player, aim).isAccepted();
            if (!accepted) {
                return Result.BLOCKED;
            }
            lastUse.put(target, System.nanoTime());
            player.swingHand(Hand.MAIN_HAND);
            return Result.THROWN;
        } finally {
            if (!accepted || returnSlot != Return.KEEP) {
                ActionTiming timing = accepted && returnSlot == Return.TIMED ? ActionTiming.UTILITY : ActionTiming.IMMEDIATE;
                ReturnScheduler.restore(mc, timing, slot, current);
            }
        }
    }

    public static void reset() {
        lastUse.clear();
    }

    /**
     * 一次投掷的判定结果。
     *
     * <p>{@code failure} 为 null 表示这一发可以出手，此时 {@code slot} 与 {@code current}
     * 就是换槽所需的信息；否则 {@code slot} 无意义，{@code failure} 是静默或提示的依据。</p>
     */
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

    /**
     * 判定这一发能不能出手；{@link #canThrow} 与 {@link #perform} 都只认这一处。
     *
     * <p>顺序即优先级：输入归属 → 有没有目标物品 → 原版冷却与重发间隔。投掷间隔放在物品
     * 判定之后，快捷栏里没有目标物品时仍然如实报告 {@link Result#NO_ITEM}。</p>
     */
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
            if (inventory.getStack(slot).isOf(target)) {
                return slot;
            }
        }
        return -1;
    }
}
