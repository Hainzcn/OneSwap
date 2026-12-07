package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.UseCooldownComponent;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;

import java.util.function.Predicate;

/**
 * 快捷栏投掷的统一实现：找格、换槽、主手交互、按需切回。
 *
 * <p>投掷角度只改写本次主手交互包的朝向，不碰客户端镜头；{@code aim} 为 null 表示
 * 沿用玩家视角，其中某一轴为 null 表示该轴不动。功能开关与投掷之后的后果（补跳、连发）
 * 由各自的入口负责，这里只保证一次投掷的槽位协议顺序。</p>
 *
 * <p>能否出手只由 {@link #resolve} 判定，{@link #canThrow} 与 {@link #perform} 共用它：
 * 两者条件必须一致，否则「先确认能出手、再去做别的动作」的调用方会白做那个动作。</p>
 */
public final class QuickThrow {
    /** 快捷栏里的末影珍珠。 */
    public static final Predicate<ItemStack> ENDER_PEARL = stack -> stack.isOf(Items.ENDER_PEARL);

    /** 快捷栏里的风弹。 */
    public static final Predicate<ItemStack> WIND_CHARGE = stack -> stack.isOf(Items.WIND_CHARGE);

    /** 同一物品两次发包的最小间隔，避免服务端冷却同步到达前重复发送。 */
    private static final long MIN_INTERVAL_NANOS = 200_000_000L;

    /** 一次投掷的结果，调用方据此决定要不要给提示。 */
    public enum Result {
        /** 物品已经出手（交互包已发出，实体由服务端生成）。 */
        THROWN,
        /** 快捷栏里没有目标物品。 */
        NO_ITEM,
        /** 条件不满足（开着界面、正在使用物品、冷却中、重发间隔内……），静默忽略。 */
        BLOCKED
    }

    /**
     * 出网前替换的朝向。某一轴为 null 表示保留玩家自己的值。
     *
     * <p>只对这一发有效：服务端收到包后会先 {@code setAngles(yaw, pitch)} 再做物品使用，
     * 所以角度必须在包发出前写进去，不能改客户端镜头。</p>
     */
    public record Aim(Float yaw, Float pitch) {
        /** 只改俯角，yaw 仍跟玩家朝向。 */
        public static Aim pitch(float pitch) {
            return new Aim(null, pitch);
        }
    }

    /** 仅供本次主手交互包消费；发送或异常后立即清空。 */
    private static Aim pendingAim;
    /** 上一次出手的物品；重发间隔按物品计，珍珠与风弹连招互不牵连。 */
    private static Item lastItem;
    private static long lastThrowNanos;

    private QuickThrow() {
    }

    /**
     * 现在按下去能不能真的出手：与 {@link #perform} 同一套判定，只是不发包。
     *
     * <p>给「先做别的动作、再投掷」的入口用：确认这一发确定发得出去，再去做那个动作，
     * 否则会白跳一次、白抬头一次。</p>
     */
    public static boolean canThrow(MinecraftClient mc, Predicate<ItemStack> target) {
        return resolve(mc, target).accepted();
    }

    /**
     * 目标物品当前的使用冷却剩余（tick），未在冷却中或快捷栏里没有该物品时为 0。
     *
     * <p>剩余量由 {@code getCooldownProgress} 的比例乘以组件里的总时长还原，精度受浮点比例限制，
     * 只用于挑时机，不能代替 {@link #perform} 的冷却判断。客户端 {@code ItemCooldownManager}
     * 的计数值在玩家 tick 中递增，同一 tick 头部与末尾读到的值相差一，调用方按采样点自行补偿。</p>
     */
    public static int cooldownTicks(MinecraftClient mc, Predicate<ItemStack> target) {
        ClientPlayerEntity player = mc.player;
        if (player == null) {
            return 0;
        }
        PlayerInventory inventory = player.getInventory();
        int slot = findSlot(inventory, inventory.getSelectedSlot(), target);
        if (slot < 0) {
            return 0;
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
    public static Result perform(MinecraftClient mc, Predicate<ItemStack> target, Aim aim, boolean returnSlot) {
        Plan plan = resolve(mc, target);
        if (!plan.accepted()) {
            return plan.failure();
        }

        ClientPlayerEntity player = mc.player;
        int slot = plan.slot();
        int current = plan.current();
        if (slot != current && !SlotSwitcher.switchTo(mc, player, slot)) {
            return Result.BLOCKED;
        }

        // 消耗会改写这个栈本身，物品要在交互之前记下
        Item item = player.getInventory().getStack(slot).getItem();
        boolean fired;
        try {
            pendingAim = aim;
            fired = fire(mc, player, target);
        } finally {
            // 无论这一发有没有发出去，标记都必须落地：留着它会让下一次普通右键也改了角度
            pendingAim = null;
        }

        if (returnSlot && slot != current) {
            SlotSwitcher.switchTo(mc, player, current);
        }
        if (!fired) {
            return Result.BLOCKED;
        }
        lastItem = item;
        lastThrowNanos = System.nanoTime();
        return Result.THROWN;
    }

    /** 供发包钩子消费一次性朝向；仅主手包会命中。 */
    public static Aim consumeAim(Hand hand) {
        if (hand != Hand.MAIN_HAND) {
            return null;
        }
        Aim aim = pendingAim;
        pendingAim = null;
        return aim;
    }

    /** 断线、换世界、死亡：未消费的朝向与重发计时作废。 */
    public static void reset() {
        pendingAim = null;
        lastItem = null;
        lastThrowNanos = 0L;
    }

    /**
     * 一次投掷的判定结果。
     *
     * <p>{@code failure} 为 null 表示这一发可以出手，此时 {@code slot} 与 {@code current}
     * 就是换槽所需的信息；否则 {@code slot} 无意义，{@code failure} 是静默或提示的依据。</p>
     */
    private record Plan(int slot, int current, Result failure) {
        static Plan accept(int slot, int current) {
            return new Plan(slot, current, null);
        }

        static Plan refuse(Result failure) {
            return new Plan(-1, -1, failure);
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
    private static Plan resolve(MinecraftClient mc, Predicate<ItemStack> target) {
        ClientPlayerEntity player = mc.player;
        if (!inputFree(mc, player)) {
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
        return Plan.accept(slot, current);
    }

    /** 输入是否归本模组使用：任何界面、正在使用物品或挖方块都另有所属。 */
    private static boolean inputFree(MinecraftClient mc, ClientPlayerEntity player) {
        if (player == null || mc.world == null || mc.interactionManager == null || mc.options == null) {
            return false;
        }
        return !player.isSpectator() && player.isAlive() && mc.currentScreen == null && !player.isUsingItem()
                && !mc.interactionManager.isBreakingBlock();
    }

    /** 同一物品在 {@link #MIN_INTERVAL_NANOS} 内已经出去过一发，就不再发第二发。 */
    private static boolean withinRepeatInterval(ItemStack stack) {
        return stack.getItem() == lastItem && System.nanoTime() - lastThrowNanos < MIN_INTERVAL_NANOS;
    }

    /** 直接执行主手物品交互；投掷物实体由服务端生成。 */
    private static boolean fire(MinecraftClient mc, ClientPlayerEntity player, Predicate<ItemStack> target) {
        // 朝向改写只对目标物品成立；手上不是它，出网的角度就无从谈起
        if (!target.test(player.getMainHandStack())) {
            return false;
        }
        if (mc.interactionManager.interactItem(player, Hand.MAIN_HAND).isAccepted()) {
            player.swingHand(Hand.MAIN_HAND);
        }
        return true;
    }

    /** 优先当前手持格，否则按槽位顺序查找目标物品。 */
    private static int findSlot(PlayerInventory inventory, int current, Predicate<ItemStack> target) {
        if (target.test(inventory.getStack(current))) {
            return current;
        }
        for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
            if (target.test(inventory.getStack(slot))) {
                return slot;
            }
        }
        return -1;
    }
}
