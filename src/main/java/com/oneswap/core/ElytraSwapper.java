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
import net.minecraft.screen.slot.Slot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Predicate;

/**
 * 鞘翅 / 胸甲的快捷切换（默认按键 R）。
 *
 * <p>语义按当前胸甲槽里是什么决定：</p>
 * <ol>
 *   <li>穿着鞘翅 → 换成背包里的胸甲；</li>
 *   <li>穿着鞘翅、背包里一件胸甲都没有 → 把鞘翅<b>脱</b>到一个空的背包格里，
 *       于是同一颗键在「只有鞘翅、没有别的甲」时自然成为穿 / 脱开关；</li>
 *   <li>穿着胸甲（任何能穿在胸甲槽、又不是鞘翅的东西）→ 换成背包里的鞘翅；</li>
 *   <li>胸甲槽是空的 → 直接把鞘翅穿上。</li>
 * </ol>
 *
 * <p>换的是「胸甲槽」与「背包里那件目标物品所在的格」这两格，所以是真正的对调：
 * 原来那件回到目标物品腾出来的格子里，不会另找地方塞，玩家摆好的背包版式不会被搅乱。
 * 背包已满也能换——这一点正是它不能改用 {@code QUICK_MOVE} 的原因：快捷移动要求有空格承接，
 * 而原版手动点击的「拿起 → 点另一格 → 放回」在满包时照样成立。</p>
 *
 * <p>和秒切那套完全独立：这里不涉及主手、不涉及攻击时序，也就不需要 {@link SlotSwitcher}
 * 的槽位同步，走的是玩家背包界面自己的 {@code clickSlot}——先在客户端本地执行一遍
 * （{@code ScreenHandler.onSlotClick}），再把变化按包发给服务端，装备、属性、
 * 服务端状态三者才是同一份。直接改 {@code PlayerInventory} 只会让客户端自说自话。</p>
 *
 * <p>触发限定在「视角自由」时：任何界面——背包、箱子、村民交易、工作台、本模组的配置页——
 * 都会盖住 {@code MinecraftClient#currentScreen}，一并被挡掉；界面开着的时候鼠标也是解锁的，
 * 玩家的注意力在别处，这时候按 R 换装备只会打断交互。按键在 {@link com.oneswap.OneSwapClient}
 * 里读取，本类只负责「能不能换、换什么」。</p>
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
        if (!InventorySwapper.returnCursorToInventory(mc, player, handler, false)) {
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

        Slot chest = handler.getSlot(chestSlot);
        Slot source = handler.getSlot(sourceSlot);
        ItemStack target = source.getStack();
        // 三步点击的每一步都必须确定能成，否则最后会把东西留在光标上（无界面时无从取出）。
        // 原版 onSlotClick 的门禁就这两条：取取得出手上的东西（canTakeItems，绑定诅咒会挡）、
        // 放得进胸甲槽（canInsert，只收 EQUIPPABLE 为 CHEST 的物品）。
        if (!source.canTakeItems(player) || !chest.canTakeItems(player) || !chest.canInsert(target)) {
            return Result.BLOCKED;
        }
        Item targetItem = target.getItem();

        // 等价于手动操作：拿起胸甲槽 → 点目标物品所在格（两件互换）→ 放回胸甲槽。
        // 创造模式改走权威设槽（见 InventorySwapper#swapSlots），不经过光标
        if (!InventorySwapper.swapSlots(mc, player, handler, chestSlot, sourceSlot)) {
            return Result.BLOCKED;
        }
        // 刚换上去的鞘翅如果剩余耐久偏低，IPN 的「快坏了就换一件」会立刻用背包里另一件顶掉它，
        // 看起来就像 R 键换了个寂寞。这一 tick 先让它别插手（见 IpnCompat）
        IpnCompat.keepArmor(chestSlot);

        ItemStack equipped = player.getEquippedStack(EquipmentSlot.CHEST);
        if (!equipped.isOf(targetItem)) {
            LOGGER.warn("[OneSwap] Chest slot does not hold the expected item after the elytra swap; it may be stuck on the cursor");
            return Result.SWAPPED;
        }
        // 换上去的那件名字走原版「快捷栏上方的物品名」露一次，和手动换装备看到的完全一样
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
        Slot chest = handler.getSlot(chestSlot);
        Slot target = handler.getSlot(targetSlot);
        if (!chest.canTakeItems(player) || !target.getStack().isEmpty() || !target.canInsert(worn)) {
            return Result.BLOCKED;
        }
        // 点击会就地改写槽里那个 ItemStack 实例，名字得先留一份
        ItemStack display = worn.copy();
        if (!InventorySwapper.swapSlots(mc, player, handler, chestSlot, targetSlot)) {
            return Result.BLOCKED;
        }
        // 胸甲槽被清空 = IPN 眼里的「装备用完了」，它会从背包里找一件鞘翅塞回来，
        // 背包里还有别的鞘翅时这一下必然发生，也就是「R 键脱不下来」的直接原因
        IpnCompat.keepArmor(chestSlot);

        if (!player.getEquippedStack(EquipmentSlot.CHEST).isEmpty()) {
            LOGGER.warn("[OneSwap] Chest slot is not empty after taking the elytra off; an item may be stuck on the cursor");
            return Result.SWAPPED;
        }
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

    /**
     * 背包里<b>最耐穿</b>的那件鞘翅（返回 {@link PlayerInventory} 索引，一件都没有则 -1）。
     *
     * <p>评分是「折算后的剩余寿命」：{@code 剩余耐久 × 耐久魔咒的期望寿命倍率}。
     * 分数相同时保留先遇到的那件，也就是仍然<b>快捷栏优先</b>。</p>
     *
     * <h2>为什么鞘翅的倍率是「等级 + 1」，而不是盔甲的 125% / 136% / 143%</h2>
     *
     * <p>1.21 的耐久是数据驱动的：{@code data/minecraft/enchantment/unbreaking.json} 里挂了两条
     * {@code remove_binomial} 效果，按 {@code #minecraft:enchantable/armor} 这个<b>物品标签</b>分流：</p>
     * <ul>
     *   <li><b>盔甲支</b>：分子 {@code 2×等级}、分母 {@code 10+5×(等级-1)}，即「抵消这次损耗」的概率
     *       为 20% / 26.7% / 30%，于是掉耐久的概率是 80% / 73.3% / 70%，期望寿命
     *       ×1.25 / ×1.364 / ×1.429 —— 正是 125% / 136% / 143%；</li>
     *   <li><b>非盔甲支</b>：分子 {@code 等级}、分母 {@code 等级 + 1}，掉耐久概率 {@code 1/(等级+1)}，
     *       期望寿命 ×(等级+1)，即 200% / 300% / 400%。</li>
     * </ul>
     *
     * <p><b>鞘翅走的是非盔甲那一支。</b>{@code #minecraft:enchantable/armor} 由头 / 胸 / 腿 / 脚
     * 四个标签拼成，而 {@code #minecraft:chest_armor} 里只有七种胸甲，没有鞘翅；鞘翅只出现在
     * {@code #minecraft:enchantable/durability} 和 {@code #minecraft:enchantable/equippable} 里。
     * 更要紧的是判据：{@code EnchantmentHelper#getItemDamage} 把<b>被损耗的那件物品</b>直接交给
     * 附魔效果，{@code match_tool} 测的就是它——所以穿在胸甲槽里也照样按非盔甲算。
     * 是不是「盔甲」看的是物品标签，不是身上哪个格子。</p>
     *
     * <p>经验修补不参与折算：它能把耐久补回来，但补多少取决于之后捡到多少经验，没有可比的量纲；
     * 两件都带修补时这里仍按当前剩余耐久排序。</p>
     */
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
