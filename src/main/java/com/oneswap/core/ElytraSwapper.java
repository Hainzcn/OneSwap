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

/**
 * 胸甲槽的两个方向操作：{@link #equip} 穿上鞘翅，{@link #unequip} 换回胸甲 / 脱下鞘翅。
 *
 * <p>两个方向分开，是因为它们绑在不同的键上：F 只负责「穿上」，R 只负责「脱下来」。
 * 一个键来回切换的写法在按住类操作（F 长按起飞）里会变得很难判——按下去那一下到底算
 * 穿还是算脱，取决于上一刻穿了什么，而长按又要求这个决定在按下瞬间就定下来。</p>
 */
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

    /** {@link #prepare} 的结果：一次胸甲槽操作要用到的全部上下文。 */
    private record Prepared(ClientPlayerEntity player, PlayerScreenHandler handler,
                            PlayerInventory inventory, int chestSlot, ItemStack worn) {
    }

    /**
     * F 点按：穿上鞘翅。已经穿着、背包里没有鞘翅或环境不允许时静默返回。
     *
     * @return 见 {@link Result}
     */
    public static Result equip(MinecraftClient mc) {
        Prepared ctx = prepare(mc);
        if (ctx == null || isElytra(ctx.worn())) {
            return Result.BLOCKED;
        }
        // 背包里可能躺着好几套鞘翅：挑「折算后还能飞最久」的那件，而不是碰到的第一件
        int sourceIndex = findBestElytra(ctx.inventory());
        return sourceIndex < 0 ? Result.NO_ELYTRA : swapInto(mc, ctx, sourceIndex);
    }

    /**
     * R 点按：脱下鞘翅。背包里有胸甲就换胸甲，没有就把鞘翅放进空背包格。
     *
     * <p>动手之前先让烟花会话把副手还回来。护航借走副手时，烟花是从主背包某一格换进副手的；
     * 如果副手原本是空的，那一格此刻正好是空的，而下面的落点选择找的正是「主背包第一个空格」。
     * 顺序反过来，鞘翅会占掉那一格，副手的归还就得另找格子、或在满背包时干等几个 tick——
     * 那正是脱鞘翅接重锤最要命的几 tick。</p>
     *
     * @return 见 {@link Result}
     */
    public static Result unequip(MinecraftClient mc) {
        Prepared ctx = prepare(mc);
        if (ctx == null || !isElytra(ctx.worn())) {
            return Result.BLOCKED;
        }
        GlideFirework.getInstance().returnOffhandNow(mc);
        int sourceIndex = find(ctx.inventory(), ElytraSwapper::isChestplate);
        // 背包里一件胸甲都没有：R 退化成「脱」，把身上这件鞘翅放回背包
        return sourceIndex < 0 ? takeOffToInventory(mc, ctx) : swapInto(mc, ctx, sourceIndex);
    }

    /**
     * 所有前置判定都在任何点击之前完成，判定不过就一格都不动。
     *
     * <p>返回 null 表示环境不允许（没开功能、开着界面、光标上还捏着东西……），调用方应当
     * 静默忽略。这不是错误，只是这一下不该动背包。</p>
     */
    private static Prepared prepare(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.elytraSwap) {
            return null;
        }
        if (mc == null || mc.player == null || mc.world == null
                || mc.interactionManager == null || mc.getNetworkHandler() == null) {
            return null;
        }
        ClientPlayerEntity player = mc.player;
        if (player.isSpectator() || !player.isAlive()) {
            return null;
        }
        // 「独占视角」的全部情形都收敛成这一条：背包、箱子、村民交易、铁砧、附魔台、
        // 本模组的配置页……在原版里都是 Screen，盖住 currentScreen 的同时也就拿走了鼠标。
        if (mc.currentScreen != null) {
            return null;
        }
        PlayerScreenHandler handler = player.playerScreenHandler;
        // 槽位编号属于「当前」这个 ScreenHandler。上面已经排除了所有界面，这里只是兜底：
        // 万一有模组在没有界面的情况下换了容器，按玩家背包算出来的编号会整片错位。
        if (player.currentScreenHandler != handler) {
            return null;
        }
        // 光标上还捏着东西（多半是关界面时留下的残留）：先真正把它放回背包，放不回去这次就什么都不做。
        // 不能「清空光标了事」——那件物品在客户端上可能只剩这一个引用，清掉就等于让它凭空消失。
        // 这里只允许放进空格：残留光标可能只是客户端的影子，对着非空格点会动到服务端的真物品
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
        int sourceSlot = InventorySwapper.findScreenSlot(ctx.handler(), ctx.inventory(), sourceIndex);
        if (sourceSlot < 0 || sourceSlot == ctx.chestSlot()) {
            return Result.BLOCKED;
        }

        if (!InventorySwapper.swapSlots(mc, ctx.player(), ctx.handler(), ctx.chestSlot(), sourceSlot)) {
            return Result.BLOCKED;
        }
        IpnCompat.keepArmor(ctx.chestSlot());
        ItemStack equipped = ctx.player().getEquippedStack(EquipmentSlot.CHEST);
        ItemNameOverlay.show(mc, equipped);
        return Result.SWAPPED;
    }

    /**
     * 脱下鞘翅：把它从胸甲槽搬到一个空的背包格。
     *
     * <p>只有「穿着鞘翅、背包里又一件胸甲都没有」才会走到这里——此时 R 没有对手可换，
     * 语义自然退化成「脱」：把鞘翅放回背包，和玩家自己把鞘翅从装备栏拖回背包是同一个结果。</p>
     *
     * <p>两步点击而不是一步：光标在旁边没有界面时是看不见的，一次 PICKUP 拿起、再一次
     * PICKUP 放下，和手动操作完全一致；中间任何一步的前提不成立就整体放弃，绝不把物品
     * 留在光标上。</p>
     */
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
