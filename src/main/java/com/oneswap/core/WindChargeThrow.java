package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.WindChargeMode;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 投掷快捷栏中的风弹；自动模式仅改写本次主手交互包的俯角，不改变玩家视角。 */
public final class WindChargeThrow {
    private static final WindChargeThrow INSTANCE = new WindChargeThrow();

    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");

    /** 限制重复投掷，避免服务端冷却同步前连续发送交互包。 */
    private static final long MIN_INTERVAL_NANOS = 200_000_000L;

    /** 仅供本次主手交互包消费；发送或异常后立即清空。 */
    private static Float pendingAimPitch;

    /** 上一次投掷的时刻，配合 {@link #MIN_INTERVAL_NANOS}。 */
    private long lastThrowNanos;

    private WindChargeThrow() {
    }

    public static WindChargeThrow getInstance() {
        return INSTANCE;
    }

    /** 一次投掷的结果，调用方据此决定要不要给提示。 */
    public enum Result {
        /** 风弹已经出手（包已发出，服务端负责生成实体）。 */
        THROWN,
        /** 快捷栏里一颗风弹都没有。 */
        NO_CHARGE,
        /** 条件不满足（没开功能、开着界面、正在用物品、冷却中……），静默忽略。 */
        BLOCKED
    }

    // ═══════════════════════════════════════════════════════════════
    // 对外入口
    // ═══════════════════════════════════════════════════════════════

    /** 前置条件通过后投掷，并按配置恢复原快捷栏。 */
    public Result throwOne(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.windChargeThrow) {
            return Result.BLOCKED;
        }
        if (mc == null || mc.player == null || mc.world == null
                || mc.interactionManager == null || mc.options == null) {
            return Result.BLOCKED;
        }
        ClientPlayerEntity player = mc.player;
        if (player.isSpectator() || !player.isAlive()) {
            return Result.BLOCKED;
        }
        // 任何界面（背包、箱子、本模组配置页）都意味着输入归界面，这时候按 C 不该投弹
        if (mc.currentScreen != null) {
            return Result.BLOCKED;
        }
        // 正在拉弓 / 进食 / 举盾：换手会把这段动作打断，和「换槽中断使用」是两回事，这里直接不掺和
        if (player.isUsingItem()) {
            return Result.BLOCKED;
        }
        // 正在挖方块：主手归挖掘，切走会中断进度
        if (mc.interactionManager.isBreakingBlock()) {
            return Result.BLOCKED;
        }

        PlayerInventory inventory = player.getInventory();
        int current = inventory.getSelectedSlot();
        int slot = findChargeSlot(inventory, current);
        if (slot < 0) {
            return Result.NO_CHARGE;
        }
        if (isCoolingDown(player, inventory.getStack(slot)) || !intervalElapsed()) {
            return Result.BLOCKED;
        }

        if (slot != current && !SlotSwitcher.switchTo(mc, player, slot)) {
            return Result.BLOCKED;
        }

        boolean auto = cfg.windChargeMode == WindChargeMode.AUTO;
        if (auto) {
            pendingAimPitch = (float) cfg.windChargeAimPitch;
        }
        boolean fired;
        try {
            fired = fire(mc, player);
        } finally {
            // 无论这一发有没有发出去，标记都必须落地：留着它会让下一次普通右键也改了角度
            pendingAimPitch = null;
        }
        lastThrowNanos = System.nanoTime();

        if (cfg.windChargeReturnSlot && slot != current) {
            SlotSwitcher.switchTo(mc, player, current);
        }
        return fired ? Result.THROWN : Result.BLOCKED;
    }

    /** 供发包钩子消费一次性俯角；仅自动模式的主手包会命中。 */
    public static Float consumeAimPitch(Hand hand) {
        if (hand != Hand.MAIN_HAND) {
            return null;
        }
        Float pitch = pendingAimPitch;
        pendingAimPitch = null;
        return pitch;
    }

    /** 断线、换世界、死亡：状态清空。 */
    public void reset() {
        pendingAimPitch = null;
        lastThrowNanos = 0L;
    }

    // ═══════════════════════════════════════════════════════════════
    // 内部
    // ═══════════════════════════════════════════════════════════════

    /** 直接执行主手物品交互；风弹实体由服务端生成。 */
    private static boolean fire(MinecraftClient mc, ClientPlayerEntity player) {
        if (mc.interactionManager == null) {
            return false;
        }
        // 自动模式的俯角改写只对风弹成立；手上不是风弹就一根手指都别动
        if (!isWindCharge(player.getMainHandStack())) {
            return false;
        }
        try {
            ActionResult result = mc.interactionManager.interactItem(player, Hand.MAIN_HAND);
            if (result.isAccepted()) {
                player.swingHand(Hand.MAIN_HAND);
            }
            return true;
        } catch (RuntimeException t) {
            LOGGER.warn("[OneSwap] Failed to throw a wind charge", t);
            return false;
        }
    }

    /** 优先当前手持格，否则按槽位顺序查找风弹。 */
    private static int findChargeSlot(PlayerInventory inventory, int current) {
        if (inventory == null) {
            return -1;
        }
        if (isWindCharge(inventory.getStack(current))) {
            return current;
        }
        for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
            if (isWindCharge(inventory.getStack(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private static boolean isWindCharge(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.isOf(Items.WIND_CHARGE);
    }

    /** 原版的物品冷却。客户端这一份由 {@code ItemCooldownUpdateS2CPacket} 同步。 */
    private static boolean isCoolingDown(ClientPlayerEntity player, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        return player.getItemCooldownManager().isCoolingDown(stack);
    }

    private boolean intervalElapsed() {
        return System.nanoTime() - lastThrowNanos >= MIN_INTERVAL_NANOS;
    }
}
