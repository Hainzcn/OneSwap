package com.oneswap.core;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;

/**
 * 与 Inventory Profiles Next（下称 IPN）的防抢手兼容层。
 *
 * <h2>为什么需要这一层</h2>
 *
 * <p>IPN 的「自动补充」每 tick 检查一次<b>主手选中格</b>（界面槽 36 + 序号）、<b>副手格</b>（45）
 * 以及<b>四个护甲槽</b>（头 5 / 胸 6 / 腿 7 / 脚 8）：上一 tick 还有东西、这一 tick 空了，
 * 它立刻认定「东西用完了」，从背包里找同款塞回去。而本模组有三个功能<b>故意</b>把这几格弄空：</p>
 * <ul>
 *   <li>烟花护航收尾——把副手那摞烟花换回背包，副手回到「原本为空」；</li>
 *   <li>长矛预备——把剑/斧换进背包，主手换成空手好让蓄力按空手的攻速算；</li>
 *   <li>鞘翅切换——穿着鞘翅、背包里又没有胸甲时，R 键退化成「脱」，胸甲槽被清空；
 *       背包里还有别的鞘翅时 IPN 会立刻把其中一件塞回胸甲槽，看起来就是「怎么都脱不下来」。</li>
 * </ul>
 *
 * <p>两边都是「同一 tick 内我方先改、IPN 在 {@code MinecraftClient#tick} 的 RETURN 处再改一次」，
 * 于是 IPN 把刚搬走的烟花/武器原样塞回来。日志里那两串<b>不是本模组发出</b>的
 * {@code PICKUP 14 → PICKUP 45}，就是 IPN 的 {@code ItemSlotMonitor#handle}：
 * {@code leftClick(找到的那一格)} + {@code leftClick(被监视的那一格)}。</p>
 *
 * <h2>IPN 有没有给别的模组留接口</h2>
 *
 * <p><b>没有。</b>它的公开 API 只覆盖「容器界面」这一层：{@code @IPNIgnore}、{@code @IPNGuiHint}、
 * {@code @IPNSlotsIgnoreForInventoryTypes}，外加可外置的 {@code ModIntegrationExport.json} /
 * {@code SlotIntegrationHints.json}。这些全是告诉 IPN「这个界面别画按钮 / 整理时别动这些槽」，
 * 与自动补充、工具替换无关。{@code IPNtoModIntegration} 那个接口方向相反——是 IPN 自己去适配
 * 别的模组用的，外部实现不了。</p>
 *
 * <p>真正对得上号的是它内部的一个字段：{@code AutoRefillHandler.profilesSwappedItems}。IPN 自己
 * 切换装备档案时也是「刚动过某一格」，于是把那一格的 id 记进去，下一次检查到这一格时
 * {@code shouldHandleItem()} 直接返回 false，<b>并把这一格的基准重置为当前状态</b>
 * （随后 {@code unhandled()} 会把 {@code storedItem} 更新成新内容），然后把这个 id 删掉。
 * 语义与本模组要的完全一致：<b>「这一下是我干的，别补，并且认下新状态」</b>。</p>
 *
 * <h2>为什么不用另外几个开关</h2>
 * <ul>
 *   <li>{@code skipTick}：只跳过一 tick 的检查，<b>不重置基准</b>。跳过之后 {@code storedItem}
 *       还停在旧值，下一 tick 照样判定「用完了」，只是把问题推迟一 tick。</li>
 *   <li>{@code disabledSlots}：会经 {@code RefillSlotsLoader#save()} 落盘成
 *       {@code refillDisabledSlots.txt}，等于偷偷改玩家的配置，而且是永久生效。</li>
 *   <li>{@code AUTOREFILL_BLACKLIST}：按物品 id 全局拉黑，烟花/剑斧的正常补充也会一起没了。</li>
 * </ul>
 *
 * <h2>实现方式</h2>
 *
 * <p>不引依赖、不写 mixin：仅在 {@code inventoryprofilesnext} 已加载时用反射拿一次
 * {@code AutoRefillHandler.INSTANCE.getProfilesSwappedItems()} 的引用缓存下来，之后每次只是
 * {@code Set#add}。IPN 不在、或版本换了拿不到，就静静退化成「什么都不做」——
 * 本模组的功能照常跑，只是没有这层保护。</p>
 */
public final class IpnCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");

    /** 玩家背包界面里副手槽的槽位号，也是 IPN 副手监视器用的 id。 */
    private static final int OFFHAND_ID = 45;
    /** 玩家背包界面里快捷栏第 0 格的槽位号：主手监视器的 id 就是 36 + 快捷栏序号。 */
    private static final int HOTBAR_SCREEN_OFFSET = 36;
    private static final int HOTBAR_SIZE = 9;
    /** 玩家背包界面里四个护甲槽：头 5 / 胸 6 / 腿 7 / 脚 8（IPN 的 WatchIds 就是这么写死的）。 */
    private static final int ARMOR_MIN_ID = 5;
    private static final int ARMOR_MAX_ID = 8;

    private static boolean failed;
    private static Collection<Object> swappedItems;

    private IpnCompat() {
    }

    /**
     * 把副手标成「刚被我们换过」：下一次 IPN 检查副手时跳过补充，并把基准认成当前内容。
     *
     * <p>只在<b>副手由非空变空</b>的那一次调用。副手本来就空时调用，会白白吃掉 IPN 后面
     * 一次正常的补充判定。</p>
     */
    public static void keepOffhand() {
        keep(OFFHAND_ID);
    }

    /**
     * 把主手的某个快捷栏格标成「刚被我们换过」。
     *
     * @param hotbarIndex 快捷栏序号 0..8；只在该格是当前选中格、且刚刚被换空时才有意义
     */
    public static void keepMainHand(int hotbarIndex) {
        if (hotbarIndex >= 0 && hotbarIndex < HOTBAR_SIZE) {
            keep(HOTBAR_SCREEN_OFFSET + hotbarIndex);
        }
    }

    /**
     * 把某个护甲槽标成「刚被我们换过」。
     *
     * <p>鞘翅切换会动胸甲槽：脱下来时那一格变空，IPN 立刻从背包里塞一件鞘翅回去
     * （背包里有几套鞘翅时必然命中），表现就是「R 键脱不下来」。换上时也可能被它的
     * 「耐久快用完就换一件」逻辑盯上。所以只要我们动过护甲槽，就打个招呼让这一 tick 别插手。</p>
     *
     * @param screenSlot 玩家背包界面里的护甲槽号（头 5 / 胸 6 / 腿 7 / 脚 8），越界则忽略
     */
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
        } catch (Throwable t) {
            // 反射拿到的集合出了任何问题，都只当这层保护不存在，绝不影响换槽本身
            failed = true;
            swappedItems = null;
        }
    }

    /**
     * 首次调用时解析 IPN 的内部状态；解析失败就放弃，不反复重试。
     *
     * <p>放在第一次真正需要用的时候解析，而不是模组初始化时：那时候 IPN 自己的初始化可能还没跑完，
     * 提前把它的类拉起来会读到还没准备好的配置，白白判成「没有接口」。</p>
     */
    @SuppressWarnings("unchecked")
    private static Collection<Object> swappedItems() {
        if (swappedItems != null || failed) {
            return swappedItems;
        }
        if (!FabricLoader.getInstance().isModLoaded("inventoryprofilesnext")) {
            // 没装就什么都不做。这一步只是一次 mod 表查询，每 tick 调也不心疼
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
                failed = true;
            }
        } catch (Throwable t) {
            // 版本对不上就当没装 IPN 的这部分功能，不要拖垮启动
            LOGGER.info("[OneSwap] Inventory Profiles Next is present but its auto-refill hook is unavailable ({}); "
                    + "skipping compatibility", t.getClass().getSimpleName());
            failed = true;
        }
        return swappedItems;
    }
}
