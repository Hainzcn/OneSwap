package com.oneswap.core;

import com.oneswap.OneSwapClient;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.EquippableComponent;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import org.slf4j.Logger;

import java.util.function.Predicate;

/**
 * 胸甲槽的两个方向操作：{@link #equip} 穿上鞘翅，{@link #unequip} 换回胸甲 / 脱下鞘翅。
 *
 * <p>两个方向绑在不同的键上，一个键来回切换的写法在按住类操作（F 长按起飞）里无法在按下
 * 瞬间定下「穿还是脱」。</p>
 */
public final class ElytraSwapper {
    private static final Logger LOGGER = OneSwapClient.LOGGER;

    /** 一次切换的结果，调用方据此决定要不要给提示。 */
    public enum Result {
        /** 已经换好了。装备变化本身就是反馈。 */
        SWAPPED,
        /** 该穿鞘翅了，但背包里没有鞘翅。 */
        NO_ELYTRA,
        /** 穿着鞘翅、背包里又没有胸甲可以换：该脱下来，但连一个空格都没有。 */
        NO_SPACE,
        /** 条件不满足（没开功能、开着界面、状态不允许……），静默忽略。 */
        BLOCKED
    }

    /** {@link #prepare} 的结果：一次胸甲槽操作要用到的全部上下文。 */
    private record Prepared(ClientPlayerEntity player, PlayerScreenHandler handler,
                            PlayerInventory inventory, int chestSlot, ItemStack worn) {
    }

    private ElytraSwapper() {
    }

    /** 是否穿着鞘翅。 */
    public static boolean wears(ClientPlayerEntity player) {
        return player.getEquippedStack(EquipmentSlot.CHEST).isOf(Items.ELYTRA);
    }

    /** F 点按：穿上鞘翅。已经穿着、背包里没有鞘翅或环境不允许时静默返回。 */
    public static Result equip(MinecraftClient mc) {
        Prepared ctx = prepare(mc);
        if (ctx == null || isElytra(ctx.worn())) {
            return Result.BLOCKED;
        }
        // 背包里可能躺着好几套鞘翅：挑折算后还能飞最久的那件
        int sourceIndex = findBestElytra(ctx.inventory());
        return sourceIndex < 0 ? Result.NO_ELYTRA : swapInto(mc, ctx, sourceIndex);
    }

    /** 收翼必须先归还烟花，防止鞘翅占用原借位槽。成功后统一结束起飞流程。 */
    public static Result unequip(MinecraftClient mc) {
        Prepared ctx = prepare(mc);
        if (ctx == null || !isElytra(ctx.worn())) {
            return Result.BLOCKED;
        }
        if (!ctx.handler().getSlot(ctx.chestSlot()).canTakeItems(ctx.player())
                || !OffhandCoordinator.beforeDetach(mc)) return Result.BLOCKED;
        int sourceIndex = find(ctx.inventory(), ElytraSwapper::isChestplate);
        Result result = sourceIndex < 0 ? takeOffToInventory(mc, ctx) : swapInto(mc, ctx, sourceIndex);
        if (result == Result.SWAPPED) TakeoffSequence.getInstance().reset();
        return result;
    }

    /**
     * 所有前置判定都在任何点击之前完成，判定不过就一格都不动。
     *
     * <p>返回 null 表示环境不允许（没开功能、开着界面、光标上还捏着东西……），调用方应当
     * 静默忽略。</p>
     */
    private static Prepared prepare(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.elytraSwap) {
            return null;
        }
        ClientPlayerEntity player = mc.player;
        if (player == null || mc.world == null || mc.interactionManager == null || mc.getNetworkHandler() == null) {
            return null;
        }
        if (player.isSpectator() || !player.isAlive()) {
            return null;
        }
        // 「独占视角」的全部情形都收敛成这一条：背包、箱子、交易、本模组配置页都是 Screen
        if (mc.currentScreen != null) {
            return null;
        }
        PlayerScreenHandler handler = player.playerScreenHandler;
        // 槽位编号属于「当前」这个 ScreenHandler；万一有模组在无界面时换了容器，按玩家背包算会整片错位
        if (player.currentScreenHandler != handler) {
            return null;
        }
        // 光标上还捏着东西时先真正放回背包，放不回去这次就什么都不做。
        // 不能「清空光标了事」——那件物品在客户端上可能只剩这一个引用
        if (!InventorySwapper.returnCursorToInventory(mc, player, handler)) {
            return null;
        }
        PlayerInventory inventory = player.getInventory();
        int chestSlot = findChestSlot(handler, inventory);
        return chestSlot < 0 ? null
                : new Prepared(player, handler, inventory, chestSlot,
                        player.getEquippedStack(EquipmentSlot.CHEST));
    }

    /** 把背包里的 sourceIndex 与胸甲槽对调，两个方向共用。 */
    private static Result swapInto(MinecraftClient mc, Prepared ctx, int sourceIndex) {
        int sourceSlot = SlotLookup.screenSlot(ctx.handler(), ctx.inventory(), sourceIndex);
        if (sourceSlot < 0 || sourceSlot == ctx.chestSlot()) {
            return Result.BLOCKED;
        }
        if (!InventorySwapper.swapSlots(mc, ctx.player(), ctx.handler(), ctx.chestSlot(), sourceSlot)) {
            return Result.BLOCKED;
        }
        IpnCompat.keepArmor(ctx.chestSlot());
        ItemNameOverlay.show(mc, ctx.player().getEquippedStack(EquipmentSlot.CHEST));
        return Result.SWAPPED;
    }

    /** 脱下鞘翅：把它从胸甲槽搬到一个空的背包格。 */
    private static Result takeOffToInventory(MinecraftClient mc, Prepared ctx) {
        int targetSlot = findEmptySlot(ctx.handler(), ctx.inventory(), ctx.chestSlot());
        if (targetSlot < 0) {
            return Result.NO_SPACE;
        }
        ItemStack display = ctx.worn().copy();
        if (!InventorySwapper.swapSlots(mc, ctx.player(), ctx.handler(), ctx.chestSlot(), targetSlot)) {
            return Result.BLOCKED;
        }
        IpnCompat.keepArmor(ctx.chestSlot());
        ItemNameOverlay.show(mc, display);
        return Result.SWAPPED;
    }

    /** 第一个空的背包格（返回屏幕槽位号），快捷栏优先；找不到返回 -1。 */
    private static int findEmptySlot(PlayerScreenHandler handler, PlayerInventory inventory, int excludedSlot) {
        int best = -1;
        int bestIndex = Integer.MAX_VALUE;
        for (int screenSlot = 0; screenSlot < handler.slots.size(); screenSlot++) {
            Slot slot = handler.getSlot(screenSlot);
            if (screenSlot != excludedSlot && !OffhandCoordinator.reserved(slot.getIndex()) && slot.getIndex() < bestIndex
                    && SlotLookup.isMainSlot(slot, inventory) && slot.getStack().isEmpty()) {
                best = screenSlot;
                bestIndex = slot.getIndex();
            }
        }
        return best;
    }

    private static boolean isElytra(ItemStack stack) {
        return stack.isOf(Items.ELYTRA);
    }

    /**
     * 胸甲：任何「能穿在胸甲槽、又不是鞘翅」的物品。
     *
     * <p>不写死物品 id：模组甲、染色皮甲、带自定义组件的甲都靠 {@code EQUIPPABLE} 组件声明槽位。</p>
     */
    private static boolean isChestplate(ItemStack stack) {
        if (stack.isEmpty() || stack.isOf(Items.ELYTRA)) {
            return false;
        }
        EquippableComponent equippable = stack.get(DataComponentTypes.EQUIPPABLE);
        return equippable != null && equippable.slot() == EquipmentSlot.CHEST;
    }

    /** 按预期剩余寿命选择鞘翅，只有一件时直接返回。 */
    private static int findBestElytra(PlayerInventory inventory) {
        int best = -1;
        long bestScore = -1L;
        int candidates = 0;
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            ItemStack stack = inventory.getStack(index);
            if (OffhandCoordinator.reserved(index) || !isElytra(stack)) {
                continue;
            }
            candidates++;
            long score = expectedLifetime(stack);
            if (score > bestScore) {
                bestScore = score;
                best = index;
            }
        }
        // 多件时留下「选了谁、凭什么」的痕迹
        if (candidates > 1) {
            LOGGER.info("[OneSwap] {} elytras in inventory, picking slot {} ({}, expected lifetime {})",
                    candidates, best, describe(inventory.getStack(best)), bestScore);
        }
        return best;
    }

    /** 折算后的剩余寿命：耐久附魔每级把掉耐久概率降到 {@code 1/(等级+1)}，可扛次数即剩余耐久 ×(等级+1)。 */
    private static long expectedLifetime(ItemStack stack) {
        int remaining = stack.getMaxDamage() - stack.getDamage();
        return remaining <= 0 ? 0L : (long) remaining * (unbreaking(stack) + 1);
    }

    private static int unbreaking(ItemStack stack) {
        return WeaponScanner.level(stack, Enchantments.UNBREAKING);
    }

    private static String describe(ItemStack stack) {
        int max = stack.getMaxDamage();
        int remaining = max - stack.getDamage();
        int level = unbreaking(stack);
        String durability = "durability " + remaining + "/" + max;
        return level > 0 ? durability + ", Unbreaking " + level : durability;
    }

    /** 在背包里按 Predicate 找第一件（快捷栏优先），返回物品栏索引。 */
    private static int find(PlayerInventory inventory, Predicate<ItemStack> wanted) {
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            if (!OffhandCoordinator.reserved(index) && wanted.test(inventory.getStack(index))) {
                return index;
            }
        }
        return -1;
    }

    /**
     * 玩家背包界面里的胸甲槽编号。
     *
     * <p>护甲槽按「头 / 胸 / 腿 / 脚」加进 {@link PlayerScreenHandler}，具体编号随版式变化，
     * 所以按「同一个 {@link PlayerInventory} 实例 + 同一个索引」定位。索引取自
     * {@link EquipmentSlot#getOffsetEntitySlotId(int)}，与 {@code PlayerInventory} 映射装备槽的方式一致。</p>
     */
    private static int findChestSlot(PlayerScreenHandler handler, PlayerInventory inventory) {
        return SlotLookup.screenSlot(handler, inventory,
                EquipmentSlot.CHEST.getOffsetEntitySlotId(PlayerInventory.MAIN_SIZE));
    }
}
