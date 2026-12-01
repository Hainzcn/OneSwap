package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.EquippableComponent;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.PlayerScreenHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Predicate;

/** 根据当前胸甲槽状态，在鞘翅与胸甲间交换；无胸甲可换时支持脱下鞘翅。 */
public final class ElytraSwapper {
    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");

    /** 一次切换的结果，调用方据此决定要不要给提示。 */
    public enum Result {
        /** 已经换好了。装备变化本身就是反馈，不需要额外提示。 */
        SWAPPED,
        /** 该穿鞘翅了，但背包里没有鞘翅。 */
        NO_ELYTRA,
        /** 穿着鞘翅、背包里又没有胸甲可以换：该脱下来，但连一个空格都没有。 */
        NO_SPACE,
        /** 条件不满足（没开功能、开着界面、状态不允许……），静默忽略。 */
        BLOCKED
    }

    private ElytraSwapper() {
    }

    /**
     * 换一次。所有前置判定都在任何点击之前完成，判定不过就一格都不动。
     *
     * @return 见 {@link Result}
     */
    public static Result toggle(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.elytraSwap) {
            return Result.BLOCKED;
        }
        if (mc == null || mc.player == null || mc.world == null
                || mc.interactionManager == null || mc.getNetworkHandler() == null) {
            return Result.BLOCKED;
        }
        ClientPlayerEntity player = mc.player;
        if (player.isSpectator() || !player.isAlive()) {
            return Result.BLOCKED;
        }
        // 「独占视角」的全部情形都收敛成这一条：背包、箱子、村民交易、铁砧、附魔台、
        // 本模组的配置页……在原版里都是 Screen，盖住 currentScreen 的同时也就拿走了鼠标。
        if (mc.currentScreen != null) {
            return Result.BLOCKED;
        }
        PlayerScreenHandler handler = player.playerScreenHandler;
        // 槽位编号属于「当前」这个 ScreenHandler。上面已经排除了所有界面，这里只是兜底：
        // 万一有模组在没有界面的情况下换了容器，按玩家背包算出来的编号会整片错位。
        if (player.currentScreenHandler != handler) {
            return Result.BLOCKED;
        }
        // 光标上还捏着东西（多半是关界面时留下的残留）：先真正把它放回背包，放不回去这次就什么都不做。
        // 不能「清空光标了事」——那件物品在客户端上可能只剩这一个引用，清掉就等于让它凭空消失。
        // 这里只允许放进空格：残留光标可能只是客户端的影子，对着非空格点会动到服务端的真物品
        if (!InventorySwapper.returnCursorToInventory(mc, player, handler)) {
            return Result.BLOCKED;
        }

        PlayerInventory inventory = player.getInventory();
        int chestSlot = findChestSlot(handler, inventory);
        if (chestSlot < 0) {
            return Result.BLOCKED;
        }

        ItemStack worn = player.getEquippedStack(EquipmentSlot.CHEST);
        int sourceIndex;
        if (isElytra(worn)) {
            sourceIndex = find(inventory, ElytraSwapper::isChestplate);
            // 背包里一件胸甲都没有：R 退化成「穿 / 脱」，第二下把身上这件鞘翅脱回背包
            if (sourceIndex < 0) {
                return unequip(mc, player, handler, inventory, chestSlot, worn);
            }
        } else {
            // 背包里可能躺着好几套鞘翅：挑「折算后还能飞最久」的那件，而不是碰到的第一件
            sourceIndex = findBestElytra(inventory);
            if (sourceIndex < 0) {
                return Result.NO_ELYTRA;
            }
        }
        int sourceSlot = InventorySwapper.findScreenSlot(handler, inventory, sourceIndex);
        if (sourceSlot < 0 || sourceSlot == chestSlot) {
            return Result.BLOCKED;
        }

        if (!InventorySwapper.swapSlots(mc, player, handler, chestSlot, sourceSlot)) {
            return Result.BLOCKED;
        }
        IpnCompat.keepArmor(chestSlot);
        ItemStack equipped = player.getEquippedStack(EquipmentSlot.CHEST);
        ItemNameOverlay.show(mc, equipped);
        return Result.SWAPPED;
    }

    /**
     * 脱下鞘翅：把它从胸甲槽搬到一个空的背包格。
     *
     * <p>只有「穿着鞘翅、背包里又一件胸甲都没有」才会走到这里——此时 R 没有对手可换，
     * 语义自然退化成「穿 / 脱」：第一下穿上，第二下脱回背包，和玩家自己把鞘翅从装备栏
     * 拖回背包是同一个结果。</p>
     *
     * <p>两步点击而不是一步：光标在旁边没有界面时是看不见的，一次 PICKUP 拿起、再一次
     * PICKUP 放下，和手动操作完全一致；中间任何一步的前提不成立就整体放弃，绝不把物品
     * 留在光标上。</p>
     */
    private static Result unequip(MinecraftClient mc, ClientPlayerEntity player, PlayerScreenHandler handler,
                                  PlayerInventory inventory, int chestSlot, ItemStack worn) {
        int targetSlot = findEmptySlot(handler, inventory, chestSlot);
        if (targetSlot < 0) {
            return Result.NO_SPACE;
        }
        ItemStack display = worn.copy();
        if (!InventorySwapper.swapSlots(mc, player, handler, chestSlot, targetSlot)) {
            return Result.BLOCKED;
        }
        IpnCompat.keepArmor(chestSlot);
        ItemNameOverlay.show(mc, display);
        return Result.SWAPPED;
    }

    /**
     * 第一个空的背包格（返回屏幕槽位号），找不到返回 -1。
     *
     * <p>快捷栏优先，和 {@link #find} 的搜索顺序一致——脱下来的东西落在玩家一眼能看到、
     * 一伸手就能拿到的地方，和原版捡起物品的填充顺序也一样。</p>
     */
    private static int findEmptySlot(PlayerScreenHandler handler, PlayerInventory inventory, int excludedSlot) {
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            int slotId = InventorySwapper.findScreenSlot(handler, inventory, index);
            if (slotId < 0 || slotId == excludedSlot) {
                continue;
            }
            if (handler.getSlot(slotId).getStack().isEmpty()) {
                return slotId;
            }
        }
        return -1;
    }

    // ═══════════════════════════════════════════════════════════════
    // 物品识别
    // ═══════════════════════════════════════════════════════════════

    private static boolean isElytra(ItemStack stack) {
        return stack != null && stack.isOf(Items.ELYTRA);
    }

    /**
     * 胸甲：任何「能穿在胸甲槽、又不是鞘翅」的物品。
     *
     * <p>不写死 {@code Items.DIAMOND_CHESTPLATE} 之类：模组甲、染色皮甲、带自定义组件的甲
     * 都靠 {@code EQUIPPABLE} 组件声明自己的槽位，判定跟着组件走才不会漏。</p>
     */
    private static boolean isChestplate(ItemStack stack) {
        if (stack == null || stack.isEmpty() || stack.isOf(Items.ELYTRA)) {
            return false;
        }
        EquippableComponent equippable = stack.get(DataComponentTypes.EQUIPPABLE);
        return equippable != null && equippable.slot() == EquipmentSlot.CHEST;
    }

    /** 按预期剩余耐久选择鞘翅；耐久附魔的倍率取决于原版物品标签。 */
    private static int findBestElytra(PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        int best = -1;
        long bestScore = -1L;
        int candidates = 0;
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            ItemStack stack = inventory.getStack(index);
            if (!isElytra(stack)) {
                continue;
            }
            candidates++;
            long score = expectedLifetime(stack);
            if (score > bestScore) {
                bestScore = score;
                best = index;
            }
        }
        // 只有一件时没什么可挑的，不用打扰日志；多件时留下「选了谁、凭什么」的痕迹
        if (candidates > 1 && best >= 0) {
            LOGGER.info("[OneSwap] {} elytras in inventory, picking slot {} ({}, expected lifetime {})",
                    candidates, best, describe(inventory.getStack(best)), bestScore);
        }
        return best;
    }

    /**
     * 折算后的剩余寿命：还能扛住多少次「损耗判定」。
     *
     * <p>耐久附魔每一级把「掉一点耐久」的概率降到 {@code 1/(等级+1)}，所以同样的剩余耐久
     * 能撑的使用次数就是 {@code 剩余耐久 × (等级+1)}。见 {@link #findBestElytra} 的推导。</p>
     */
    private static long expectedLifetime(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 0L;
        }
        int max = stack.getMaxDamage();
        int remaining = max - stack.getDamage();
        if (remaining <= 0) {
            return 0L;
        }
        return (long) remaining * (unbreakingLevel(stack) + 1);
    }

    /** 耐久魔咒等级，没有则 0。附魔是数据驱动的，只能按 key 在这件物品的附魔表里对。 */
    private static int unbreakingLevel(ItemStack stack) {
        ItemEnchantmentsComponent enchantments =
                stack.getOrDefault(DataComponentTypes.ENCHANTMENTS, ItemEnchantmentsComponent.DEFAULT);
        for (var entry : enchantments.getEnchantmentEntries()) {
            if (entry.getKey().matchesKey(Enchantments.UNBREAKING)) {
                return entry.getIntValue();
            }
        }
        return 0;
    }

    /** 日志里怎么描述一件鞘翅：剩余耐久 / 上限，外加耐久等级。 */
    private static String describe(ItemStack stack) {
        int max = stack.getMaxDamage();
        int remaining = max - stack.getDamage();
        int level = unbreakingLevel(stack);
        return level > 0
                ? "durability " + remaining + "/" + max + ", Unbreaking " + level
                : "durability " + remaining + "/" + max;
    }

    /**
     * 在背包里按 Predicate 找第一件，返回 {@link PlayerInventory} 索引，找不到返回 -1。
     *
     * <p>从 0 扫到 {@link PlayerInventory#MAIN_SIZE}，也就是<b>快捷栏优先</b>：
     * 玩家把备用装备摆在手上的概率远高于摆在背包深处。</p>
     */
    private static int find(PlayerInventory inventory, Predicate<ItemStack> wanted) {
        if (inventory == null) {
            return -1;
        }
        for (int index = 0; index < PlayerInventory.MAIN_SIZE; index++) {
            ItemStack stack = inventory.getStack(index);
            if (wanted.test(stack)) {
                return index;
            }
        }
        return -1;
    }

    // ═══════════════════════════════════════════════════════════════
    // 槽位定位
    // ═══════════════════════════════════════════════════════════════

    /**
     * 玩家背包界面里的胸甲槽编号。
     *
     * <p>护甲槽在 {@link PlayerScreenHandler} 里是按「头 / 胸 / 腿 / 脚」的顺序加进去的，
     * 具体编号会随界面版式调整，所以不写死 6：按「同一个 {@link PlayerInventory} 实例 +
     * 同一个索引」去找。索引取自 {@link EquipmentSlot#getOffsetEntitySlotId(int)}——
     * {@code PlayerInventory} 自己也是用它把装备槽映射到背包索引的。</p>
     */
    private static int findChestSlot(PlayerScreenHandler handler, PlayerInventory inventory) {
        int armorIndex = EquipmentSlot.CHEST.getOffsetEntitySlotId(PlayerInventory.MAIN_SIZE);
        return InventorySwapper.findScreenSlot(handler, inventory, armorIndex);
    }
}
