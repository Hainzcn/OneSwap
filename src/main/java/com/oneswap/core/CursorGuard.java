package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 光标上的东西该回哪儿：记住它是从哪一格拿起来的，关界面之前先把它放回去。
 *
 * <h2>原版是怎么处理的</h2>
 * <p>捏着一摞东西关界面时，服务端 {@code ScreenHandler#onClosed} 会
 * {@code offerOrDropStack} → {@code PlayerInventory#offerOrDrop}，落点由 {@code offer} 决定：
 * <b>先找能合并的格</b>（选中格 → 副手格 → 0..35 顺扫），<b>再找空格</b>（{@code getEmptySlot}
 * 从索引 0 扫起，也就是<b>快捷栏优先</b>），都没有才丢到脚下（MC-224946 被 Mojang 标为 WAI）。
 * 于是「从背包第 20 格拿起来、按 E 关掉」的结果是被塞进快捷栏——不是丢，但位置全乱了。</p>
 *
 * <p>客户端这边 {@code onClosed} 第一句就是 {@code if (!(player instanceof ServerPlayerEntity)) return}，
 * 所以那份 {@code cursorStack} <b>不会被清</b>，会以「界面关了但光标上还捏着东西」的形式留在
 * {@code playerScreenHandler} 里，直到下一次整包同步。我们自己的 {@link ElytraSwapper} 与
 * 副手借还都靠 {@code getCursorStack().isEmpty()} 判断「光标干净」，于是全部被这个影子挡死——
 * 这也是当初想「清空光标」的原因，可清空会让物品凭空消失（见 git 历史里的踩坑记录）。</p>
 *
 * <h2>这里的做法</h2>
 * <p>在<b>关闭界面的包发出之前</b>，用真实的 {@code PICKUP} 点击把光标那摞放回<b>原来那一格</b>，
 * 放不下再退到「同类未满格 → 主背包空格 → 快捷栏空格」。点击是真的，服务端与客户端一起生效，
 * 关闭时服务端那份光标已经是空的，{@code onClosed} 自然无事可做，物品也不会被挪进快捷栏。</p>
 *
 * <p>「来源格」由 {@link #beforeClick}/{@link #afterClick} 观察每一次 {@code clickSlot} 得到：
 * 光标从空变非空的那一次点击，就是「拿起来」的那一次。全程只做加法，不改任何原版状态，
 * 判断不出来就什么都不做——宁可让原版按它的规则处理，也不能再出现「清空光标吞物品」。</p>
 */
public final class CursorGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");

    /** 一次关闭最多试这么多次点击，防止某个格子反复「放进去一点又放不进去」时卡成死循环。 */
    private static final int MAX_CLICKS = 8;

    /** 最近一次「把东西拿起来」发生在哪个 ScreenHandler 上；null 表示光标来源未知。 */
    private static ScreenHandler originHandler;
    /** 拿起来时点的屏幕槽位号；-1 表示不知道。 */
    private static int originSlot = -1;

    /** 当前这次点击之前的快照，用于在 RETURN 时比对。 */
    private static boolean cursorEmptyBefore;
    private static int clickedSlot = -1;

    private CursorGuard() {
    }

    // ═══════════════════════════════════════════════════════════════
    // 观察点击：光标是从哪一格拿起来的
    // ═══════════════════════════════════════════════════════════════

    /** {@code ClientPlayerInteractionManager#clickSlot} 的 HEAD：记下点击前的样子。 */
    public static void beforeClick(ScreenHandler handler, int slotId) {
        clickedSlot = handler == null ? -1 : slotId;
        cursorEmptyBefore = handler != null && handler.getCursorStack().isEmpty();
    }

    /** {@code ClientPlayerInteractionManager#clickSlot} 的 RETURN：看点击之后光标是什么。 */
    public static void afterClick(ScreenHandler handler) {
        int slot = clickedSlot;
        clickedSlot = -1;
        if (handler == null) {
            return;
        }
        if (handler.getCursorStack().isEmpty()) {
            // 放下了（或者这一下没拿东西）：来源记到这里为止
            originSlot = -1;
            originHandler = null;
            return;
        }
        // 光标从空变非空 = 这一下是「从 slot 拿起来」。已经在手里又点了别处（只放下了一部分、
        // 或者往同一摞上又合了一堆）就保留最早的来源——那才是「原位」。
        if (cursorEmptyBefore && slot >= 0 && slot < handler.slots.size()) {
            originSlot = slot;
            originHandler = handler;
        }
    }

    /** 该画面下光标物品的来源槽位；不知道或换过画面时返回 -1。 */
    public static int originOf(ScreenHandler handler) {
        return handler != null && handler == originHandler ? originSlot : -1;
    }

    // ═══════════════════════════════════════════════════════════════
    // 关界面之前：把光标那摞放回去
    // ═══════════════════════════════════════════════════════════════

    /**
     * 关闭界面前调一次：把光标上的东西放回背包。
     *
     * <p>调用点在 {@code ClientPlayerEntity#closeHandledScreen} 的 HEAD——那一句之后才会发
     * {@code CloseHandledScreenC2SPacket} 并在客户端把 {@code currentScreenHandler} 换掉，所以此时
     * 点击包一定排在关闭包前面，服务端会先看见「物品已经放好」再看见「界面关了」。</p>
     *
     * <p>创造模式整段跳过：那里的光标经常只是客户端克隆（从物品列表拖出来的那摞服务端从没记录过），
     * 按它去点击会被服务端理解成「从空格取东西」，物品就在这一来一回里没了（MC-225010 那类幽灵物品）。
     * 死亡时也跳过，那条路原版自己会处理掉落。</p>
     */
    public static void returnBeforeClose(MinecraftClient mc, ClientPlayerEntity player) {
        try {
            handleClose(mc, player);
        } finally {
            // 不管这一轮做了什么都把来源清掉：下一次打开界面是一张新画面
            originSlot = -1;
            originHandler = null;
            clickedSlot = -1;
        }
    }

    private static void handleClose(MinecraftClient mc, ClientPlayerEntity player) {
        if (mc == null || player == null || mc.interactionManager == null) {
            return;
        }
        ScreenHandler handler = player.currentScreenHandler;
        if (handler == null || handler.getCursorStack().isEmpty()) {
            return;
        }
        if (!player.isAlive() || player.isSpectator() || player.isInCreativeMode()) {
            return;
        }

        ItemStack before = handler.getCursorStack().copy();
        int origin = originOf(handler);
        int clicks = 0;
        boolean usedOrigin = false;

        while (!handler.getCursorStack().isEmpty() && clicks < MAX_CLICKS) {
            int target = clicks == 0 ? pickOrigin(handler, player, origin) : -1;
            if (target < 0) {
                target = pickTarget(handler, player, handler.getCursorStack());
            }
            if (target < 0) {
                break;
            }
            int countBefore = handler.getCursorStack().getCount();
            mc.interactionManager.clickSlot(handler.syncId, target, 0, SlotActionType.PICKUP, player);
            clicks++;
            if (target == origin) {
                usedOrigin = true;
            }
            // 点完没少东西（槽位门禁挡了/服务端没认）：再点也是白点，交回原版
            if (handler.getCursorStack().getCount() >= countBefore) {
                break;
            }
        }

        ItemStack after = handler.getCursorStack();
        if (after.isEmpty()) {
            LOGGER.info("[OneSwap] Returned {} x{} from the cursor to {}", before.getItem(), before.getCount(),
                    usedOrigin ? "its original slot" : "the inventory");
        } else {
            LOGGER.warn("[OneSwap] {} x{} does not fit into the inventory, handing the cursor stack over to vanilla",
                    after.getItem(), after.getCount());
        }
    }

    /**
     * 原位：那一格现在得真的能收下这件东西，否则宁可另找地方，也不能把那一格的东西换到光标上。
     *
     * <p>而且只认<b>玩家自己背包里的格子</b>：工作台、铁砧、附魔台这些容器在关闭时会把输入格
     * <b>整格丢到地上</b>（{@code onClosed → dropInventory}），把物品放回那儿等于替玩家把它扔了。
     * 从箱子里拿起来的东西因此会落到背包里——和原版「关界面时塞回背包」的语义一致，只是不再
     * 优先进快捷栏。</p>
     */
    private static int pickOrigin(ScreenHandler handler, ClientPlayerEntity player, int origin) {
        if (origin < 0 || origin >= handler.slots.size()) {
            return -1;
        }
        Slot slot = handler.slots.get(origin);
        if (slot.inventory != player.getInventory()) {
            return -1;
        }
        return canPutInto(slot, handler.getCursorStack(), player) ? origin : -1;
    }

    /**
     * 除原位之外的落点：主背包的同类未满格 → 主背包空格 → 快捷栏同类未满格 → 快捷栏空格。
     *
     * <p>只看<b>玩家自己背包</b>的槽位（同一个 {@link PlayerInventory} 实例、索引 0..35）：箱子/工作台
     * 的格子属于别的容器，把玩家的东西塞进去等于替他「存」了，不是关界面该干的事。顺序上快捷栏
     * 排在最后，正是为了修掉「一关背包东西就跳进快捷栏」。</p>
     */
    private static int pickTarget(ScreenHandler handler, ClientPlayerEntity player, ItemStack moving) {
        PlayerInventory inventory = player.getInventory();
        int mergeStorage = -1;
        int emptyStorage = -1;
        int mergeHotbar = -1;
        int emptyHotbar = -1;
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (slot.inventory != inventory) {
                continue;
            }
            int index = slot.getIndex();
            if (index < 0 || index >= PlayerInventory.MAIN_SIZE) {
                continue;
            }
            boolean hotbar = index < WeaponScanner.HOTBAR_SIZE;
            ItemStack stack = slot.getStack();
            if (stack.isEmpty()) {
                if (slot.canInsert(moving)) {
                    if (hotbar && emptyHotbar < 0) {
                        emptyHotbar = i;
                    } else if (!hotbar && emptyStorage < 0) {
                        emptyStorage = i;
                    }
                }
            } else if (canMerge(stack, moving) && slot.canInsert(moving)) {
                if (hotbar && mergeHotbar < 0) {
                    mergeHotbar = i;
                } else if (!hotbar && mergeStorage < 0) {
                    mergeStorage = i;
                }
            }
        }
        if (mergeStorage >= 0) {
            return mergeStorage;
        }
        if (emptyStorage >= 0) {
            return emptyStorage;
        }
        return mergeHotbar >= 0 ? mergeHotbar : emptyHotbar;
    }

    /**
     * 往这一格点一下 PICKUP 会不会「安放」而不是「互换」。
     *
     * <p>空格：{@code insertStack} 直接放进去；同类未满：合并。别的物品就不行了——那一下会把
     * 那一格的东西换到光标上，等于替玩家重排背包，所以一律不点。</p>
     */
    private static boolean canPutInto(Slot slot, ItemStack moving, ClientPlayerEntity player) {
        if (!slot.canInsert(moving)) {
            return false;
        }
        ItemStack stack = slot.getStack();
        return stack.isEmpty() || canMerge(stack, moving);
    }

    private static boolean canMerge(ItemStack inSlot, ItemStack moving) {
        return ItemStack.areItemsAndComponentsEqual(inSlot, moving)
                && inSlot.getCount() < inSlot.getMaxCount();
    }
}
