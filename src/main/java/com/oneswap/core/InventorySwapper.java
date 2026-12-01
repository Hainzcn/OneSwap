package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 背包路径的秒切：当快捷栏里没有目标武器、但主背包里有的时候，用一次原始的「与快捷栏交换」
 * 点击把武器换到手边。重锤与长矛两条路径共用这套操作。
 *
 * <p>和 {@link SlotSwitcher} 的区别：那条路只改 selectedSlot（不动物品），这条路会真的
 * 移动物品，所以必须由服务器认可——走 {@code clickSlot(..., SlotActionType.SWAP, ...)}，
 * 行为等价于按住数字键点背包里的物品。</p>
 *
 * <p>为什么还能秒切：{@code clickSlot} 会先在客户端本地执行一遍（{@code ScreenHandler.onSlotClick}），
 * 然后才发 {@code ClickSlotC2SPacket}。客户端本地换完，本次攻击的客户端预测用的就是新武器；
 * 服务器按包序先处理换物品、再处理攻击，用的也是新武器。而属性修饰符要等 tick 结束时的
 * 装备变更收集才刷新，所以伤害/攻速仍然是旧武器的——和快捷栏路径同一个原理。</p>
 */
public final class InventorySwapper {
    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");

    private InventorySwapper() {
    }

    /**
     * 光标上还挂着东西时，把它<b>放回主背包</b>——绝不直接清空，也绝不动快捷栏。
     *
     * <p>没有界面时鼠标光标本不该带着东西：真出现在这里，说明界面关掉时客户端这份
     * {@code cursorStack} 没跟上服务端。直接 {@code setCursorStack(EMPTY)} 会让物品凭空消失
     * （它可能只剩客户端这一个引用），所以我们真的把它「放」进一个背包格。</p>
     *
     * <p><b>落点只认主背包</b>（{@link PlayerInventory} 索引 9..35）。快捷栏那九格是玩家用数字键
     * 直接摸的，被外来物品顶掉一格非常难受——以前这里是「顺着槽位号找第一个空格」，主背包一满
     * 就顺势塞进快捷栏，看着就像物品自己跳进手里。现在主背包放不下时宁可不放：物品原样留在
     * 光标上，玩家打开背包就能看见它，自己决定往哪儿搁。</p>
     *
     * <p>创造模式走 {@code CreativeInventoryAction}（服务端按包里的内容直接设槽位），
     * 生存模式走一次 PICKUP 点击——两条路都能让服务端真的收到这件物品。</p>
     *
     * @param allowMerge 是否允许合并到同类物品格里（合并只是把数量叠上去，不占新格子）
     * @return 光标是否已经空了（空才说明接下来可以安全地发点击包）
     */
    public static boolean returnCursorToInventory(MinecraftClient mc, ClientPlayerEntity player,
                                                  ScreenHandler handler, boolean allowMerge) {
        if (handler == null) {
            return false;
        }
        ItemStack cursor = handler.getCursorStack();
        if (cursor.isEmpty()) {
            return true;
        }
        if (mc == null || player == null || mc.interactionManager == null) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        int target = allowMerge ? findMergeSlot(handler, inventory, cursor) : -1;
        if (target < 0) {
            target = findEmptyStorageSlot(handler, inventory, cursor);
        }
        if (target < 0) {
            LOGGER.warn("[OneSwap] Cursor still holds {} x{}, no free main-inventory slot to put it back; leaving it on the cursor",
                    cursor.getItem(), cursor.getCount());
            return false;
        }
        LOGGER.info("[OneSwap] Cursor holds {} x{}, returning it to main-inventory slot {}",
                cursor.getItem(), cursor.getCount(), target);

        if (player.isInCreativeMode()) {
            // 创造模式：光标上那摞往往只是客户端克隆（服务端光标是空的），点击会被理解成
            // 「从空格取东西」，物品就在这一来一回里没了。改成直接设槽位，服务端照单全收
            ItemStack moving = cursor.copy();
            if (!setSlotCreative(mc, player, handler, target, moving)) {
                return false;
            }
            handler.setCursorStack(ItemStack.EMPTY);
            return true;
        }

        mc.interactionManager.clickSlot(handler.syncId, target, 0, SlotActionType.PICKUP, player);
        // 点击之后光标上是一个新实例，必须重新取一次；继续用原来那个引用会「永远非空」，
        // 于是又对着一个空格补一发空点击，白白多一个包
        ItemStack remaining = handler.getCursorStack();
        if (!remaining.isEmpty()) {
            // 只合并进去一部分，剩下的还得找空格（同样只找主背包）
            int rest = findEmptyStorageSlot(handler, inventory, remaining);
            if (rest >= 0) {
                mc.interactionManager.clickSlot(handler.syncId, rest, 0, SlotActionType.PICKUP, player);
            }
        }
        if (!handler.getCursorStack().isEmpty()) {
            LOGGER.warn("[OneSwap] {} x{} left on the cursor (inventory full), handing it over to vanilla",
                    handler.getCursorStack().getItem(), handler.getCursorStack().getCount());
            return false;
        }
        return true;
    }

    /**
     * 创造模式下把某个屏幕槽位的内容直接设成给定物品。
     *
     * <p>{@code CreativeInventoryActionC2SPacket} 是创造模式专用的权威通道：服务端收到后直接
     * {@code playerScreenHandler.getSlot(slot).setStack(stack)}，不经过光标、不做取放判定。
     * 这正是它比 PICKUP 点击可靠的地方——创造模式的光标物品经常只存在于客户端（从物品列表
     * 拖出来的那摞根本没在服务端出现过），按光标去点击只会两边对不上。</p>
     *
     * <p>只在创造模式可用：生存服务端会直接忽略这个包。</p>
     */
    public static boolean setSlotCreative(MinecraftClient mc, ClientPlayerEntity player,
                                          ScreenHandler handler, int screenSlot, ItemStack stack) {
        if (mc == null || mc.interactionManager == null || player == null || handler == null) {
            return false;
        }
        if (!player.isInCreativeMode()) {
            return false;
        }
        // 服务端那份 slot 编号永远是玩家背包界面的编号：开着箱子/工作台时两套编号对不上，
        // 这时候硬设会把物品写到别的格里去，宁可不做
        if (handler != player.playerScreenHandler) {
            return false;
        }
        // 服务端只接受 1..45 这批「玩家自己的槽位」
        if (screenSlot < 1 || screenSlot > 45) {
            return false;
        }
        // 本地先对齐，避免等服务端同步那一两 tick 里读到旧值
        handler.getSlot(screenSlot).setStack(stack.copy());
        mc.interactionManager.clickCreativeStack(stack.copy(), screenSlot);
        return true;
    }

    /**
     * 把两个屏幕槽位对调。
     *
     * <p>生存模式走「拿起 A → 点 B → 放回 A」三次 PICKUP，等价于手动操作，装备与属性会跟着
     * 一起更新；创造模式走两次权威设槽——因为创造模式的光标语义和生存不一样，点击很容易
     * 在客户端算出结果、服务端却按另一份状态执行，最后物品就消失在中间。</p>
     */
    public static boolean swapSlots(MinecraftClient mc, ClientPlayerEntity player,
                                    PlayerScreenHandler handler, int slotA, int slotB) {
        if (handler == null || mc == null || mc.interactionManager == null) {
            return false;
        }
        if (player.isInCreativeMode()) {
            ItemStack a = handler.getSlot(slotA).getStack().copy();
            ItemStack b = handler.getSlot(slotB).getStack().copy();
            return setSlotCreative(mc, player, handler, slotA, b)
                    && setSlotCreative(mc, player, handler, slotB, a);
        }
        PlayerInventory inventory = player.getInventory();
        int selected = inventory.getSelectedSlot();
        boolean offhandEmptyBefore = player.getOffHandStack().isEmpty();
        boolean heldEmptyBefore = inventory.getStack(selected).isEmpty();
        mc.interactionManager.clickSlot(handler.syncId, slotA, 0, SlotActionType.PICKUP, player);
        mc.interactionManager.clickSlot(handler.syncId, slotB, 0, SlotActionType.PICKUP, player);
        mc.interactionManager.clickSlot(handler.syncId, slotA, 0, SlotActionType.PICKUP, player);
        // 通用对调偶尔也会把副手或当前选中格换空（胸甲→空背包格之类），同样跟 IPN 打招呼
        if (!offhandEmptyBefore && player.getOffHandStack().isEmpty()) {
            IpnCompat.keepOffhand();
        }
        if (!heldEmptyBefore && inventory.getStack(selected).isEmpty()) {
            IpnCompat.keepMainHand(selected);
        }
        return true;
    }

    /**
     * 主背包里第一个空的、放得下这摞东西的格子（屏幕槽位号）。
     *
     * <p>只认主背包（索引 9..35），跳过快捷栏与副手——见
     * {@link #returnCursorToInventory} 里对快捷栏的说明。</p>
     */
    private static int findEmptyStorageSlot(ScreenHandler handler, PlayerInventory inventory, ItemStack moving) {
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (!isStorageSlot(slot, inventory)) {
                continue;
            }
            if (slot.getStack().isEmpty() && slot.canInsert(moving)) {
                return i;
            }
        }
        return -1;
    }

    /** 找一个同物品、还有空位的格子（原版关界面时就是先合并再找空格）。 */
    private static int findMergeSlot(ScreenHandler handler, PlayerInventory inventory, ItemStack moving) {
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (!isPlayerMainSlot(slot, inventory)) {
                continue;
            }
            ItemStack stack = slot.getStack();
            if (stack.isEmpty() || !ItemStack.areItemsAndComponentsEqual(stack, moving)) {
                continue;
            }
            if (stack.getCount() < stack.getMaxCount() && slot.canInsert(moving)) {
                return i;
            }
        }
        return -1;
    }

    /** 玩家主背包 / 快捷栏的那一格（副手槽也挂在玩家背包上，但它只有一格，放进去等于换个地方藏）。 */
    private static boolean isPlayerMainSlot(Slot slot, PlayerInventory inventory) {
        return slot.inventory == inventory && slot.getIndex() < PlayerInventory.MAIN_SIZE;
    }

    /** 主背包（不含快捷栏）的那一格。 */
    private static boolean isStorageSlot(Slot slot, PlayerInventory inventory) {
        return slot.inventory == inventory
                && slot.getIndex() >= WeaponScanner.HOTBAR_SIZE
                && slot.getIndex() < PlayerInventory.MAIN_SIZE;
    }

    /**
     * 把主背包里 index 处的物品与「当前选中的快捷栏槽位」交换。
     *
     * <p>向前换出用这个：要求来源非空，并要求交换后选中槽里确实躺着那件物品，
     * 否则不声称成功，避免后续逻辑错位。</p>
     *
     * @return true 表示客户端本地已完成交换（攻击可以继续）
     */
    public static boolean swapIntoSelectedSlot(MinecraftClient mc, ClientPlayerEntity player, int inventoryIndex) {
        if (mc == null || player == null || mc.interactionManager == null) {
            return false;
        }
        if (inventoryIndex < WeaponScanner.HOTBAR_SIZE || inventoryIndex >= PlayerInventory.MAIN_SIZE) {
            return false;
        }
        PlayerInventory inventory = player.getInventory();
        ItemStack moving = inventory.getStack(inventoryIndex);
        if (moving.isEmpty()) {
            return false;
        }
        // 交换后 moving 这个 Instack 实例可能已被就地改动，先把物品类型存下来再比较
        net.minecraft.item.Item movingItem = moving.getItem();

        int hotbar = inventory.getSelectedSlot();
        if (!swapWithHotbar(mc, player, inventoryIndex, hotbar)) {
            return false;
        }

        // 本地预测应当已经把武器换到选中的快捷栏格；没换成功就别声称完成
        ItemStack nowHeld = inventory.getStack(hotbar);
        return !nowHeld.isEmpty() && nowHeld.isOf(movingItem);
    }

    /**
     * 把主背包 index 处的物品与指定的快捷栏格交换（{@code button} = 快捷栏序号）。
     *
     * <p>{@link SlotActionType#SWAP} 用的是「数字键序号」而不是当前选中格，所以换回时
     * 可以指定当初换出去的那一格，不受玩家中途滚轮的影响。不做非空校验、不校验结果：
     * 换回时背包格可能已经是空栈（原来手持空手），那种情况也必须能照常换回。</p>
     *
     * @return true 表示点击包已经发出（客户端本地也已执行）
     */
    public static boolean swapWithHotbar(MinecraftClient mc, ClientPlayerEntity player,
                                         int inventoryIndex, int hotbarSlot) {
        if (mc == null || player == null || mc.interactionManager == null) {
            return false;
        }
        if (inventoryIndex < WeaponScanner.HOTBAR_SIZE || inventoryIndex >= PlayerInventory.MAIN_SIZE) {
            return false;
        }
        if (hotbarSlot < 0 || hotbarSlot >= WeaponScanner.HOTBAR_SIZE) {
            return false;
        }

        PlayerInventory inventory = player.getInventory();
        // 打开了箱子/工作台之类的容器时，槽位编号属于另一个 ScreenHandler，不能按玩家背包算
        PlayerScreenHandler handler = player.playerScreenHandler;
        if (player.currentScreenHandler != handler) {
            return false;
        }

        int screenSlot = findScreenSlot(handler, inventory, inventoryIndex);
        if (screenSlot < 0) {
            return false;
        }

        // 换完之后这一格可能空出来。它是当前选中格的话，主手在 IPN 眼里就是「武器用完了」，
        // 它会在本 tick 末尾从背包里把武器塞回来，正好抵消这次换手——先打个招呼（见 IpnCompat）
        boolean emptyBefore = inventory.getStack(hotbarSlot).isEmpty();
        mc.interactionManager.clickSlot(handler.syncId, screenSlot, hotbarSlot, SlotActionType.SWAP, player);
        // 物品真的换了位置，选锤缓存立刻作废，别让同一 tick 的后半段读到旧结论
        WeaponScanner.invalidateMaceCache();
        if (!emptyBefore && inventory.getStack(hotbarSlot).isEmpty()
                && inventory.getSelectedSlot() == hotbarSlot) {
            IpnCompat.keepMainHand(hotbarSlot);
        }
        return true;
    }

    /**
     * 把某个屏幕槽位与<b>副手</b>对调，等价于玩家对着那一格按 <b>F 键</b>（换手）。
     *
     * <p>这是「副手那摞东西要挪个地方」的最短路径：一次点击、只取决于这两个槽位，
     * 中间没有光标可出错。1.21.11 的 {@code ScreenHandler#internalOnSlotClick} 里 SWAP 分支
     * 允许 {@code button} 取 0..8（快捷栏）或 <b>40</b>（副手），40 正是 F 键用的那个值。</p>
     *
     * <p>为什么不用三次 PICKUP：「拿起 → 点目标格 → 放回」在<b>目标格是空</b>的时候第三步会退化成
     * 一次空点击，而这三步全压在光标上——客户端光标只要残留一点影子（关界面留下的那种），整串
     * 操作就歪了。SWAP 只取决于这两个槽位，两类问题一起免掉。</p>
     *
     * <p>另外：副手被换空的那一下必须跟 IPN 打招呼（见 {@link IpnCompat}），否则它会把这件事
     * 当成「烟花用完了」，下一 tick 从背包里补一摞回来。</p>
     *
     * @param screenSlot 目标屏幕槽位；副手那件东西会被换到这一格，这一格原来的东西进副手
     */
    public static boolean swapWithOffhand(MinecraftClient mc, ClientPlayerEntity player,
                                          ScreenHandler handler, int screenSlot) {
        if (mc == null || mc.interactionManager == null || player == null || handler == null) {
            return false;
        }
        if (screenSlot < 0 || screenSlot >= handler.slots.size()) {
            return false;
        }
        // 同上：副手被换空时 IPN 会当成「烟花用完了」立刻从背包补一摞回来，
        // 那正是「副手切不回空手」的直接原因
        boolean emptyBefore = player.getOffHandStack().isEmpty();
        mc.interactionManager.clickSlot(handler.syncId, screenSlot, PlayerInventory.OFF_HAND_SLOT,
                SlotActionType.SWAP, player);
        if (!emptyBefore && player.getOffHandStack().isEmpty()) {
            IpnCompat.keepOffhand();
        }
        return true;
    }

    /**
     * 在玩家背包的 ScreenHandler 里找出某个物品栏索引对应的槽位编号，找不到返回 -1。
     *
     * <p>不写死 9 / 36 这些偏移：直接按「同一个 Inventory 实例 + 同一个 index」匹配，
     * 这样护甲槽、副手槽不会被误认。{@link ElytraSwapper} 用它定位胸甲槽，故公开。</p>
     */
    public static int findScreenSlot(PlayerScreenHandler handler, PlayerInventory inventory, int inventoryIndex) {
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (slot.inventory == inventory && slot.getIndex() == inventoryIndex) {
                return i;
            }
        }
        return -1;
    }
}
