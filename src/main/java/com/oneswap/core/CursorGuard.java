package com.oneswap.core;

import com.oneswap.OneSwapClient;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import org.slf4j.Logger;

/** 记录光标物品的来源，并在关闭界面前尝试安全归还。 */
public final class CursorGuard {
    private static final Logger LOGGER = OneSwapClient.LOGGER;

    /** 一次关闭最多试这么多次点击，防止某个格子反复「放进去一点又放不进去」时卡成死循环。 */
    private static final int MAX_CLICKS = 8;

    /** 最近一次「把东西拿起来」发生在哪个 ScreenHandler 上；null 表示光标来源未知。 */
    private static ScreenHandler originHandler;
    /** 拿起来时点的屏幕槽位号；-1 表示不知道。 */
    private static int originSlot = -1;

    /** 当前这次点击之前的快照，用于在 RETURN 时比对。 */
    private static boolean cursorEmptyBefore;
    private static int clickedSlot = -1;

    /** 归还落点的优先级，数值小的先用。 */
    private static final int MERGE_STORAGE = 0;
    private static final int EMPTY_STORAGE = 1;
    private static final int MERGE_HOTBAR = 2;
    private static final int EMPTY_HOTBAR = 3;

    private record Choice(int priority, int slot) {
    }

    private CursorGuard() {
    }

    /** {@code ClientPlayerInteractionManager#clickSlot} 的 HEAD：记下点击前的样子。 */
    public static void beforeClick(ScreenHandler handler, int slotId) {
        clickedSlot = handler == null ? -1 : slotId;
        cursorEmptyBefore = handler != null && handler.getCursorStack().isEmpty();
    }

    /** 根据点击前后的光标状态更新来源槽位。 */
    public static void afterClick(ScreenHandler handler) {
        int slot = clickedSlot;
        clickedSlot = -1;
        if (handler == null) {
            return;
        }
        if (handler.getCursorStack().isEmpty()) {
            // 放下了（或者这一下没拿东西）：来源记到这里为止
            clearOrigin();
            return;
        }
        // 光标从空变非空 = 这一下是「从 slot 拿起来」。已经在手里又点了别处（只放下了一部分、
        // 或者往同一摞上又合了一堆）就保留最早的来源——那才是「原位」
        if (cursorEmptyBefore && SlotLookup.validSlot(handler, slot)) {
            originSlot = slot;
            originHandler = handler;
        }
    }

    /** 该画面下光标物品的来源槽位；不知道或换过画面时返回 -1。 */
    public static int originOf(ScreenHandler handler) {
        return handler != null && handler == originHandler ? originSlot : -1;
    }

    /** 关闭界面前归还光标物品，并清除本次来源记录。 */
    public static void returnBeforeClose(MinecraftClient mc, ClientPlayerEntity player) {
        try {
            handleClose(mc, player);
        } finally {
            // 不管这一轮做了什么都把来源清掉：下一次打开界面是一张新画面
            clearOrigin();
            clickedSlot = -1;
        }
    }

    private static void clearOrigin() {
        originSlot = -1;
        originHandler = null;
    }

    private static void handleClose(MinecraftClient mc, ClientPlayerEntity player) {
        if (mc.interactionManager == null) {
            return;
        }
        ScreenHandler handler = player.currentScreenHandler;
        if (handler == null || handler.getCursorStack().isEmpty()
                || !player.isAlive() || player.isSpectator() || player.isInCreativeMode()) {
            return;
        }

        ItemStack before = handler.getCursorStack().copy();
        int origin = originOf(handler);
        boolean usedOrigin = false;
        for (int clicks = 0; clicks < MAX_CLICKS && !handler.getCursorStack().isEmpty(); clicks++) {
            int target = clicks == 0 ? pickOrigin(handler, player, origin) : -1;
            if (target < 0) {
                target = pickTarget(handler, player, handler.getCursorStack());
            }
            if (target < 0) {
                break;
            }
            int countBefore = handler.getCursorStack().getCount();
            mc.interactionManager.clickSlot(handler.syncId, target, 0, SlotActionType.PICKUP, player);
            usedOrigin |= target == origin;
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

    /** 仅当来源槽仍属于玩家背包且可接收物品时才原位归还。 */
    private static int pickOrigin(ScreenHandler handler, ClientPlayerEntity player, int origin) {
        if (!SlotLookup.validSlot(handler, origin)) {
            return -1;
        }
        Slot slot = handler.slots.get(origin);
        if (slot.inventory != player.getInventory()) {
            return -1;
        }
        return SlotLookup.canReceive(slot, handler.getCursorStack(), player) ? origin : -1;
    }

    /** 按主背包优先、快捷栏兜底的顺序选择可合并或空槽。 */
    private static int pickTarget(ScreenHandler handler, ClientPlayerEntity player, ItemStack moving) {
        PlayerInventory inventory = player.getInventory();
        Choice best = null;
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (!SlotLookup.isMainSlot(slot, inventory) || OffhandCoordinator.reserved(slot.getIndex())) {
                continue;
            }
            int priority = priorityOf(slot, moving);
            if (priority >= 0 && (best == null || priority < best.priority())) {
                best = new Choice(priority, i);
            }
        }
        return best == null ? -1 : best.slot();
    }

    private static int priorityOf(Slot slot, ItemStack moving) {
        boolean hotbar = PlayerInventory.isValidHotbarIndex(slot.getIndex());
        if (slot.getStack().isEmpty()) {
            return slot.canInsert(moving) ? (hotbar ? EMPTY_HOTBAR : EMPTY_STORAGE) : -1;
        }
        return SlotLookup.canMerge(slot, moving) ? (hotbar ? MERGE_HOTBAR : MERGE_STORAGE) : -1;
    }
}
