package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.EquippableComponent;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Predicate;

/**
 * 鞘翅 / 胸甲的快捷切换（默认按键 R）。
 *
 * <p>语义只有三条，按当前胸甲槽里是什么决定：</p>
 * <ol>
 *   <li>穿着鞘翅 → 换成背包里的胸甲；</li>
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
        /** 该穿胸甲了，但背包里没有胸甲。 */
        NO_CHESTPLATE,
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
        // 光标上挂着东西时绝对不碰：此时再点一下就可能把它塞进胸甲槽或覆盖掉背包格。
        // 无界面状态下光标本该永远是空的，真不空就说明有别的东西在动这个容器。
        if (!handler.getCursorStack().isEmpty()) {
            return Result.BLOCKED;
        }

        PlayerInventory inventory = player.getInventory();
        int chestSlot = findChestSlot(handler, inventory);
        if (chestSlot < 0) {
            return Result.BLOCKED;
        }

        boolean wearingElytra = isElytra(player.getEquippedStack(EquipmentSlot.CHEST));
        int sourceIndex = wearingElytra ? find(inventory, ElytraSwapper::isChestplate)
                : find(inventory, ElytraSwapper::isElytra);
        if (sourceIndex < 0) {
            return wearingElytra ? Result.NO_CHESTPLATE : Result.NO_ELYTRA;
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
        // 中间那一下之后光标上拿的是原来那件胸甲，所以最后一步是「放」而不是「换」。
        mc.interactionManager.clickSlot(handler.syncId, chestSlot, 0, SlotActionType.PICKUP, player);
        mc.interactionManager.clickSlot(handler.syncId, sourceSlot, 0, SlotActionType.PICKUP, player);
        mc.interactionManager.clickSlot(handler.syncId, chestSlot, 0, SlotActionType.PICKUP, player);

        ItemStack equipped = player.getEquippedStack(EquipmentSlot.CHEST);
        if (!equipped.isOf(targetItem)) {
            LOGGER.warn("[OneSwap] 鞘翅切换后胸甲槽内容与预期不符，物品可能停在光标上");
            return Result.SWAPPED;
        }
        // 换上去的那件名字走原版「快捷栏上方的物品名」露一次，和手动换装备看到的完全一样
        ItemNameOverlay.show(mc, equipped);
        return Result.SWAPPED;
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
