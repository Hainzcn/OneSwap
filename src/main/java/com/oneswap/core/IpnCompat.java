package com.oneswap.core;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.player.PlayerInventory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;

/** 标记本模组主动清空的槽位，避免 IPN 自动补充立即还原物品。 */
public final class IpnCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");

    /** 玩家背包界面里副手槽的槽位号，也是 IPN 副手监视器用的 id。 */
    private static final int OFFHAND_ID = 45;
    /** 玩家背包界面里快捷栏第 0 格的槽位号：主手监视器的 id 就是 36 + 快捷栏序号。 */
    private static final int HOTBAR_SCREEN_OFFSET = 36;
    /** 玩家背包界面里四个护甲槽：头 5 / 胸 6 / 腿 7 / 脚 8（IPN 的 WatchIds 这么写死）。 */
    private static final int ARMOR_MIN_ID = 5;
    private static final int ARMOR_MAX_ID = 8;

    private static boolean unavailable;
    private static Collection<Object> swappedItems;

    private IpnCompat() {
    }

    /** 标记副手槽，避免 IPN 将本模组移走的物品立即补回。 */
    public static void keepOffhand() {
        keep(OFFHAND_ID);
    }

    /**
     * 把主手的某个快捷栏格标成「刚被我们换过」。
     *
     * @param hotbarIndex 快捷栏序号 0..8；只在该格是当前选中格、且刚刚被换空时才有意义
     */
    public static void keepMainHand(int hotbarIndex) {
        if (PlayerInventory.isValidHotbarIndex(hotbarIndex)) {
            keep(HOTBAR_SCREEN_OFFSET + hotbarIndex);
        }
    }

    /** 标记玩家界面中的护甲槽（5..8）。 */
    public static void keepArmor(int screenSlot) {
        if (screenSlot >= ARMOR_MIN_ID && screenSlot <= ARMOR_MAX_ID) {
            keep(screenSlot);
        }
    }

    private static void keep(int screenSlot) {
        Collection<Object> set = swappedItems();
        if (set == null) {
            return;
        }
        try {
            // 同一个 id 重复加没有意义：IPN 读到就会删，留着只会在下一次误伤一次正常补充
            set.add(screenSlot);
        } catch (RuntimeException | LinkageError t) {
            LOGGER.debug("[OneSwap] Disabling the Inventory Profiles Next slot hook", t);
            unavailable = true;
            swappedItems = null;
        }
    }

    /** 首次需要时懒加载并缓存 IPN 状态；失败后不再重试。 */
    @SuppressWarnings("unchecked")
    private static Collection<Object> swappedItems() {
        if (swappedItems != null || unavailable) {
            return swappedItems;
        }
        if (!FabricLoader.getInstance().isModLoaded("inventoryprofilesnext")) {
            unavailable = true;
            return null;
        }
        try {
            Class<?> handlerClass = Class.forName("org.anti_ad.mc.ipnext.event.autorefill.AutoRefillHandler");
            Field instanceField = handlerClass.getField("INSTANCE");
            Object handler = instanceField.get(null);
            Method getter = handlerClass.getMethod("getProfilesSwappedItems");
            Object value = getter.invoke(handler);
            if (value instanceof Collection<?> collection) {
                swappedItems = (Collection<Object>) collection;
                LOGGER.info("[OneSwap] Hooked Inventory Profiles Next auto-refill: slots we empty ourselves "
                        + "will not be refilled immediately");
            } else {
                unavailable = true;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError t) {
            // 版本对不上就当没装 IPN 的这部分功能，不要拖垮启动
            LOGGER.info("[OneSwap] Inventory Profiles Next is present but its auto-refill hook is unavailable ({}); "
                    + "skipping compatibility", t.getClass().getSimpleName());
            unavailable = true;
        }
        return swappedItems;
    }
}
