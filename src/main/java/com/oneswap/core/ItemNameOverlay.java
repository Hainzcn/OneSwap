package com.oneswap.core;

import com.oneswap.mixin.InGameHudAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.ItemStack;

/** 借用原版快捷栏物品提示显示指定物品名，并在结束时恢复当前手持物提示状态。 */
public final class ItemNameOverlay {
    /** 原版 {@code InGameHud#tick} 里的基数：40 tick 再乘以通知显示时间。 */
    private static final int BASE_FADE = 40;

    private static ItemStack shown = ItemStack.EMPTY;
    private static int fade;
    /** 触发时选中的快捷栏格。玩家自己换槽后就让位，别把人家新物品的名字盖掉。 */
    private static int shownSlot = -1;

    private ItemNameOverlay() {
    }

    /** 显示一次某件物品的名字。空栈直接忽略。 */
    public static void show(MinecraftClient mc, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        // 拷一份：换下来的那件接下来会被塞进背包格，引用随时可能被就地改写
        shown = stack.copy();
        shownSlot = mc == null || mc.player == null ? -1 : mc.player.getInventory().getSelectedSlot();
        double displayTime = 1.0;
        if (mc != null && mc.options != null) {
            Double value = mc.options.getNotificationDisplayTime().getValue();
            if (value != null) {
                displayTime = value;
            }
        }
        fade = Math.max(10, (int) (BASE_FADE * displayTime));
    }

    /** 由 {@code InGameHudMixin} 在 {@code InGameHud#tick} 收尾处调用。 */
    public static void tick(InGameHud hud, MinecraftClient mc) {
        if (fade <= 0) {
            return;
        }
        InGameHudAccessor accessor = (InGameHudAccessor) hud;
        ClientPlayerEntity player = mc == null ? null : mc.player;
        fade--;
        if (fade <= 0 || player == null) {
            // 正常结束：把 currentStack 对齐回选中格，原版下一 tick 就不会把它当成
            // 「手上的东西变了」再弹一次快捷栏物品的名字
            accessor.oneswap$setCurrentStack(player == null ? ItemStack.EMPTY
                    : player.getInventory().getSelectedStack());
            accessor.oneswap$setHeldItemTooltipFade(0);
            clear();
            return;
        }
        if (shownSlot >= 0 && player.getInventory().getSelectedSlot() != shownSlot) {
            // 玩家自己换了槽：立刻让位。currentStack 置空，原版下一 tick 会自己把新物品的名字弹出来
            accessor.oneswap$setCurrentStack(ItemStack.EMPTY);
            accessor.oneswap$setHeldItemTooltipFade(0);
            clear();
            return;
        }
        accessor.oneswap$setCurrentStack(shown);
        accessor.oneswap$setHeldItemTooltipFade(fade);
    }

    private static void clear() {
        shown = ItemStack.EMPTY;
        shownSlot = -1;
        fade = 0;
    }
}
