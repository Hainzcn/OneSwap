package com.oneswap.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 纯 JSON 配置，不依赖 Cloth Config / Mod Menu，减少运行期依赖。
 * 文件位置：&lt;游戏目录&gt;/config/oneswap.json
 */
public final class OneSwapConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static OneSwapConfig instance;

    /** 总开关，对应按键（默认 P）。 */
    public boolean enabled = true;

    /** 重锤路径总开关；关闭时不影响长矛路径。 */
    public boolean maceSwap = true;

    /** 剑 -> 锤。 */
    public boolean swordToMace = true;
    /** 斧 -> 锤。 */
    public boolean axeToMace = true;
    /** 锤 -> 剑，攻击后自动切回。 */
    public boolean maceToSword = true;
    /** 锤 -> 斧，攻击后自动切回。 */
    public boolean maceToAxe = true;

    /** 固定回切延迟，单位毫秒。0 表示攻击方法返回时立即切回。 */
    public int returnDelayMs = 0;

    /** 是否在 [minDelayMs, maxDelayMs] 之间随机取回切延迟。 */
    public boolean randomizeDelay = true;
    /** 抖动下限（毫秒）。 */
    public int minDelayMs = 0;
    /** 抖动上限（毫秒）。 */
    public int maxDelayMs = 150;

    // ── 长矛路径的回切延迟，与重锤完全独立 ───────────────────────
    /** 长矛路径的固定回切延迟，单位毫秒。0 表示前刺返回时立即切回。 */
    public int spearReturnDelayMs = 0;
    /** 长矛路径是否随机抖动。 */
    public boolean spearRandomizeDelay = true;
    /** 长矛路径抖动下限（毫秒）。 */
    public int spearMinDelayMs = 0;
    /** 长矛路径抖动上限（毫秒）。 */
    public int spearMaxDelayMs = 150;

    /** 是否绕过原版手持武器蓄力门禁；启用后由突进间隔计时。 */
    public boolean spearResetLungeCooldown = true;

    /** 突进最短间隔（毫秒）；右键始终使用，左键仅在重置蓄力开启时使用。 */
    public int spearLungeIntervalMs = 250;

    /** 旧版 tick 字段，仅用于把老配置文件迁移成毫秒；迁移后置 null，不再写回。 */
    @Deprecated
    private Integer returnDelayTicks;
    @Deprecated
    private Integer minDelayTicks;
    @Deprecated
    private Integer maxDelayTicks;

    /** 仅在下落时触发切换。关闭后站地面也会切锤（此时固定选破甲/密度锤）。 */
    public boolean onlySwapWhenFalling = true;

    /** 快捷栏没有锤时，允许把主背包里的锤交换上来完成秒切（会产生真实的物品移动，攻击后立刻换回）。 */
    public boolean inventoryMaceSwap = true;

    /** 是否优先使用快捷栏重锤；关闭后会与主背包候选一起评分。 */
    public boolean preferHotbarMace = true;

    /** 长矛秒切开关；左键与右键触发条件由 {@link SwapController} 分别处理。 */
    public boolean spearSwap = true;

    /**
     * 快捷栏没有长矛时，允许把主背包里的长矛交换上来完成秒切。
     *
     * <p>与 {@link #inventoryMaceSwap} 同一个思路：会产生真实的物品移动，因此攻击结束
     * （前刺包发出）后立刻原路换回，<b>不受</b> {@link #spearReturnDelayMs} 与抖动设置影响。
     * 选中格在换出前是空手时也能正确换回（换回那一步允许空栈）。</p>
     */
    public boolean inventorySpearSwap = true;

    /**
     * 手持剑/斧时，按住右键进入「预备」状态：主手临时换成空手，松开右键换回原武器。
     *
     * <p>预备期间玩家自己按左键就是一次突进——那时手上真的是空手，{@code ATTACK_SPEED} 已经
     * 跨 tick 刷成 4.0，原版蓄力门禁自然只要求 5 tick，不需要任何同 tick 偷换手的技巧。
     * 剑/斧同时在默认黑名单里，所以右键预备是它们唯一的突进入口。</p>
     *
     * <p>副手攥着盾牌/弓/食物时会让路（那些物品的右键要用），准星对着方块时也不抢。
     * 判定细节见 {@link com.oneswap.core.SwapController}。</p>
     */
    public boolean spearRightClick = true;

    /**
     * 滑翔烟花护航：滑翔中手持剑/斧按住右键，副手临时换成烟花火箭并按飞行时间续发。
     *
     * <p>开启后这个状态下的右键不再走 {@link #spearRightClick} 的「预备换空手」——右手空了
     * 副手就用不上，烟花一发也发不出去。间隔取烟花自己的飞行时间（1/2/3 秒），松开右键把
     * 副手原物换回来。细则见 {@link com.oneswap.core.GlideFirework}。</p>
     */
    public boolean glideFirework = true;

    /**
     * 鞘翅起跳助推：起飞会话开始时附带的烟花护航。
     *
     * <p>现在由 F 键起飞流程驱动：长按 F 起跳、展翼后副手换烟花，按住就一直按飞行时间续发。
     * 关掉它不影响起飞本身，只是不碰副手。</p>
     */
    public boolean glideBoost = true;

    /**
     * F 键一键起飞（默认按键 F）：点按穿上鞘翅，长按直接起跳、展翼并接烟花护航。
     *
     * <p>「点按 / 长按」只决定收尾，不决定起点：按下那一下先把鞘翅穿好，只有起跳要等
     * {@link #takeoffHoldMs}；起飞之后按 {@link #takeoffMinEscortMs} 决定松手还续发多久
     * （默认 0，松手即收）。</p>
     *
     * <p>起跳那一下往 {@code PlayerInput} 注入一 tick 的 jump，之后不再模拟「双击空格」——
     * 创造模式的飞行开关也盯着 jump 上升沿，第二次按下会把玩家切成悬停而不是滑翔。展翼改为
     * 到跳跃顶点时按原版路径发 {@code START_FALL_FLYING}；顶点由竖直速度转负判定，
     * 细则见 {@link com.oneswap.core.TakeoffSequence}。</p>
     */
    public boolean takeoff = true;

    /**
     * 长按判定（毫秒）：按住超过这个时间才起跳，短按只负责穿鞘翅。
     *
     * <p>这是起飞链条上唯一的人为等待——后面的展翼时刻由物理决定（跳跃顶点 300ms），
     * 不能压。所以手感迟钝时优先调这一项：1 tick = 50ms，默认 150ms（3 tick），
     * 最低 50ms（1 tick，此时点按基本等同于起跳，只穿鞘翅要用 R 之外的时机留神）。</p>
     */
    public int takeoffHoldMs = 150;

    /**
     * 起跳后到展翼的最短延时（毫秒），默认 300ms。
     *
     * <p>原版跳跃初速 0.42 格/tick、重力 0.08、阻力 0.98，第 6 tick 到达顶点
     * （累计 1.25 格），正好 300ms。在顶点展翼可以吃满这段高度；更早展翼会把上升速度
     * 直接吃掉，等于把高度砍掉小半。这里只是下限——真正的展翼时机还要等竖直速度转负，
     * 所以跳跃强化、从高处跳下都会自动顺延到各自的顶点。</p>
     *
     * <p>只约束「从地面起跳」那一段。流程从空中接管时（下落中按 F、走下悬崖、脱离载具）
     * 没有本模组注入的上升段，不等这个下限。</p>
     */
    public int takeoffDeployMs = 300;

    /**
     * 起跳后最短护航（毫秒）：默认 0，松手即收。
     *
     * <p>曾经默认 1 秒，用来保证「点按起飞」也能真正飞出去。现在点按只穿鞘翅、起跳本身
     * 就要按住过门槛，展翼之后有没有这一段只影响手感，不影响能不能飞；而飞行途中按 F
     * 又完全是按住式护航，两者统一成「松手就还副手」更跟手。需要离地保障的场合再往上调。</p>
     */
    public int takeoffMinEscortMs = 0;

    /**
     * 风弹一键投掷（默认按键 C）：按一下把快捷栏里的风弹朝脚下丢出去，把自己弹起来。
     *
     * <p>两次使用场景是同一个动作的两头——站在地上弹起来接鞘翅，或者从高处掉下来时补一发
     * 拉出砸击需要的跌距。投掷前后会自动切槽并切回，细则见
     * {@link com.oneswap.core.WindChargeThrow}。</p>
     */
    public boolean windChargeThrow = true;

    /**
     * 投掷模式：手动 / 自动。
     *
     * <p><b>手动</b>只负责切到风弹并按下右键，投掷角度由玩家自己的视角决定；
     * <b>自动</b>不改视角，把交互包里的俯角改写成 {@link #windChargeAimPitch}——
     * 效果相当于「玩家低头扔了一发」，但镜头纹丝不动。两者的实现路径见
     * {@link com.oneswap.config.WindChargeMode} 与 {@link com.oneswap.core.WindChargeThrow}。</p>
     */
    public WindChargeMode windChargeMode = WindChargeMode.AUTO;

    /**
     * 自动模式的投掷俯角，单位度，取值 0–90。
     *
     * <p>90 是正下方：风弹从眼高（约 1.62 格）笔直砸到脚边，爆炸中心几乎就在脚下，
     * 推力全部变成向上的速度，这是弹得最高的一档。往小调会让风弹落在身前一点——
     * 水平分量变大、垂直分量变小，适合「往前上方顶」而不是「原地拔高」。</p>
     */
    public int windChargeAimPitch = 90;

    /**
     * 投掷后是否切回原来那一格。
     *
     * <p>默认切回：投掷只是手段，弹起来之后玩家要么按空格接滑翔、要么左键砸下去，
     * 手上该是他自己的剑 / 锤。关掉的话会停在风弹那一格上，方便连投。</p>
     */
    public boolean windChargeReturnSlot = true;

    // ── 长矛秒切的触发名单 ───────────────────────────────────────
    /** 空手的物品 id。空栈的 getItem() 就是 AIR，所以名单里可以直接用这个 id 表示「空手」。 */
    public static final String EMPTY_HAND_ID = "minecraft:air";
    /**
     * 默认黑名单：长矛、重锤、剑、斧、挖矿工具、木棍，其余物品照常可触发。
     *
     * <p>黑名单的语义就是「手持这些物品时左键不触发突进」——剑/斧在里面，是因为它们要留给
     * 普通挥击；想手持剑/斧也能突进，用右键（见 {@link #spearRightClick}）。</p>
     *
     * <p>工具与木棍同理：拿着镐/铲/锄单击左键通常是挖或敲，木棍是建造/合成时最常攥在手里的东西，
     * 都不该变成突进。</p>
     */
    private static final List<String> DEFAULT_SPEAR_BLACKLIST = List.of(
            "#minecraft:spears", "minecraft:mace", "#minecraft:swords", "#minecraft:axes",
            "#minecraft:pickaxes", "#minecraft:shovels", "#minecraft:hoes", "minecraft:stick");
    /** v1 时代的默认黑名单，只用于把老配置文件迁移成新默认值。 */
    private static final List<String> LEGACY_SPEAR_BLACKLIST = List.of(
            "#minecraft:spears", "#minecraft:swords", "#minecraft:axes", "minecraft:mace");
    /** v2 时代的默认黑名单，只在迁移时用来判断「玩家没动过」。 */
    private static final List<String> LEGACY2_SPEAR_BLACKLIST = List.of(
            "#minecraft:spears", "#minecraft:swords", "#minecraft:axes", "minecraft:mace",
            "#minecraft:pickaxes", "#minecraft:shovels", "#minecraft:hoes", "minecraft:stick");
    /** v3 时代的默认黑名单（剑/斧被移出过一版），同样只在迁移时用。 */
    private static final List<String> LEGACY3_SPEAR_BLACKLIST = List.of(
            "#minecraft:spears", "minecraft:mace",
            "#minecraft:pickaxes", "#minecraft:shovels", "#minecraft:hoes", "minecraft:stick");
    /** 默认白名单：只有空手。 */
    private static final List<String> DEFAULT_SPEAR_WHITELIST = List.of(EMPTY_HAND_ID);

    /** 名单模式：黑名单（命中不触发）/ 白名单（未命中不触发）。 */
    public SpearFilterMode spearFilterMode = SpearFilterMode.BLACKLIST;

    /**
     * 黑名单条目，语法见 {@link com.oneswap.core.TriggerFilter}：
     * {@code minecraft:x} / {@code #minecraft:x} / {@code *}。
     */
    public List<String> spearBlacklist = new ArrayList<>(DEFAULT_SPEAR_BLACKLIST);

    /** 白名单条目，语法同黑名单。 */
    public List<String> spearWhitelist = new ArrayList<>(DEFAULT_SPEAR_WHITELIST);

    /** 当前默认名单的版本，迁移与「恢复默认」都以它为准。 */
    public static final int FILTER_DEFAULTS_VERSION = 4;

    /**
     * 默认名单的版本号，只用来做一次性的迁移。
     *
     * <p>1 = 矛/剑/斧/锤；2 = 再加上镐/铲/锄/木棍；3 = 把剑与斧移出黑名单（那一版想让单击也突进）；
     * 4 = 把剑与斧加回黑名单——黑名单本就是「手持这些物品时左键不触发」的意思，剑/斧的突进入口
     * 改由右键承担。旧配置文件里没有这个字段，加载时按「原始 JSON 里有没有它」判断要不要补，
     * 补完写回 4——之后玩家自己改的条目不会被每次启动又改回去。</p>
     */
    public int filterDefaultsVersion = FILTER_DEFAULTS_VERSION;

    /**
     * 鞘翅相关默认值的版本。
     *
     * <p>1 = 「起跳后最短护航」由 1000 ms 改为 0（松手即收）；
     * 2 = 「起飞长按判定」由 250 ms 改为 150 ms（3 tick，原来按下到起跳要等 5 tick）。</p>
     */
    public static final int ELYTRA_DEFAULTS_VERSION = 2;

    /** 旧版「起跳后最短护航」的默认值，迁移时用来区分「没改过」和「手动设过」。 */
    private static final int LEGACY_TAKEOFF_ESCORT_MS = 1000;

    /** 旧版「起飞长按判定」的默认值，同上。 */
    private static final int LEGACY_TAKEOFF_HOLD_MS = 250;

    /**
     * 鞘翅默认值的版本号，只用来做一次性的迁移。
     *
     * <p>旧配置文件里没有这个字段，加载时按「原始 JSON 里有没有它」判断要不要补。补的时候
     * 只把仍然是旧默认值（1000 ms）的那一份归零——玩家自己调过的数值保留，之后也不会每次
     * 启动又被改回去。</p>
     */
    public int elytraDefaultsVersion = ELYTRA_DEFAULTS_VERSION;

    /**
     * 某个模式的默认条目（副本，调用方随便改）。
     *
     * <p>给名单编辑界面的「恢复默认」用：它只改工作副本，仍要用户点保存才生效。</p>
     */
    public static List<String> defaultSpearFilter(SpearFilterMode mode) {
        return new ArrayList<>(mode == SpearFilterMode.WHITELIST
                ? DEFAULT_SPEAR_WHITELIST
                : DEFAULT_SPEAR_BLACKLIST);
    }

    /** 当前生效的名单（只读视图用）。 */
    public List<String> activeSpearFilter() {
        List<String> list = this.spearFilterMode == SpearFilterMode.WHITELIST ? this.spearWhitelist : this.spearBlacklist;
        return list != null ? list : List.of();
    }

    /** 判定“正在下落”所需的最小跌落高度，同时用于触发门禁与锤子状态判定。 */
    public double fallThreshold = 1.5;

    /** 高空判定阈值；低空优先风爆连击，达到阈值后按实际伤害选择。 */
    public double highFallThreshold = 3.0;

    /** 启用群怪感知后，围攻时优先风爆滞空；关闭时不维护威胁状态。 */
    public boolean crowdAwareness = true;

    /** 群怪判定的半径（格）。以玩家碰撞箱为中心，水平垂直同距。 */
    public double crowdRadius = 8.0;

    /** 群怪判定的阈值：半径内敌对生物数达到这个值就算身处怪群。 */
    public int crowdThreshold = 2;

    /**
     * 玩家敌友自动区分，<b>默认关闭</b>。
     *
     * <p>打开后靠原版 {@code EntityDamageS2CPacket} 记账：从第一次被某个玩家打开始算一分钟窗口，
     * 窗口内累计被打掉超过 5 点血就判为敌对，敌对维持一分钟，期间再挨打就续期。</p>
     *
     * <p>口径是「实际掉血」，护甲/抗性/保护都会让它小于原始伤害，所以高防御时要多挨几下才够阈值。
     * 队友误伤无法分辨——客户端拿不到队伍信息，只能靠阈值和自动赦免兜住，所以默认不开。</p>
     */
    public boolean hostilePlayerTracking = false;

    /** 换槽时中断正在使用的物品（拉弓、举盾），避免动作卡住。 */
    public boolean stopUsingItemOnSwap = true;

    /**
     * 鞘翅快捷切换（默认按键 R）：按下就把胸甲槽里的东西和背包里的另一半对调。
     *
     * <p>穿着鞘翅换胸甲、穿着胸甲换鞘翅、什么都没穿时直接穿鞘翅。只在没有任何界面
     * （背包、箱子、村民交易……）时才响应，详见 {@link com.oneswap.core.ElytraSwapper}。</p>
     */
    public boolean elytraSwap = true;

    /** 快捷栏提示。 */
    public boolean showToggleMessage = true;

    private OneSwapConfig() {
    }

    public static OneSwapConfig get() {
        if (instance == null) {
            load();
        }
        return instance;
    }

    /**
     * 一份全默认值的配置，供界面的「重置」按钮取默认值用。
     *
     * <p>新实例、不读盘、不写盘，也不影响 {@link #get()} 的单例。</p>
     */
    public static OneSwapConfig defaults() {
        return new OneSwapConfig();
    }

    /**
     * 把当前配置整份恢复成默认值（配置界面的「恢复默认」按钮）。
     *
     * <p>逐字段赋值而不是换单例：界面和其它地方都持有 {@code OneSwapConfig.get()} 的引用，
     * 换实例会让它们指向旧对象，名单列表的引用也会失联。这里只改内容，引用不动。</p>
     */
    public void resetToDefaults() {
        copyFrom(new OneSwapConfig());
    }

    /**
     * 是否与默认值有出入，用于决定「恢复默认」按钮亮不亮。
     *
     * <p>直接比对两边的序列化结果，省得以后每加一个字段都要手动补一条比较。</p>
     */
    public boolean isModified() {
        return !GSON.toJson(this).equals(GSON.toJson(new OneSwapConfig()));
    }

    private void copyFrom(OneSwapConfig other) {
        this.enabled = other.enabled;
        this.maceSwap = other.maceSwap;
        this.swordToMace = other.swordToMace;
        this.axeToMace = other.axeToMace;
        this.maceToSword = other.maceToSword;
        this.maceToAxe = other.maceToAxe;
        this.returnDelayMs = other.returnDelayMs;
        this.randomizeDelay = other.randomizeDelay;
        this.minDelayMs = other.minDelayMs;
        this.maxDelayMs = other.maxDelayMs;
        this.returnDelayTicks = other.returnDelayTicks;
        this.minDelayTicks = other.minDelayTicks;
        this.maxDelayTicks = other.maxDelayTicks;
        this.onlySwapWhenFalling = other.onlySwapWhenFalling;
        this.inventoryMaceSwap = other.inventoryMaceSwap;
        this.preferHotbarMace = other.preferHotbarMace;
        this.spearSwap = other.spearSwap;
        this.inventorySpearSwap = other.inventorySpearSwap;
        this.spearRightClick = other.spearRightClick;
        this.glideFirework = other.glideFirework;
        this.glideBoost = other.glideBoost;
        this.takeoff = other.takeoff;
        this.takeoffHoldMs = other.takeoffHoldMs;
        this.takeoffMinEscortMs = other.takeoffMinEscortMs;
        this.takeoffDeployMs = other.takeoffDeployMs;
        this.windChargeThrow = other.windChargeThrow;
        this.windChargeMode = other.windChargeMode;
        this.windChargeAimPitch = other.windChargeAimPitch;
        this.windChargeReturnSlot = other.windChargeReturnSlot;
        this.spearReturnDelayMs = other.spearReturnDelayMs;
        this.spearRandomizeDelay = other.spearRandomizeDelay;
        this.spearMinDelayMs = other.spearMinDelayMs;
        this.spearMaxDelayMs = other.spearMaxDelayMs;
        this.spearResetLungeCooldown = other.spearResetLungeCooldown;
        this.spearLungeIntervalMs = other.spearLungeIntervalMs;
        this.spearFilterMode = other.spearFilterMode;
        this.spearBlacklist = new ArrayList<>(other.spearBlacklist);
        this.spearWhitelist = new ArrayList<>(other.spearWhitelist);
        this.filterDefaultsVersion = other.filterDefaultsVersion;
        this.elytraDefaultsVersion = other.elytraDefaultsVersion;
        this.fallThreshold = other.fallThreshold;
        this.highFallThreshold = other.highFallThreshold;
        this.crowdAwareness = other.crowdAwareness;
        this.crowdRadius = other.crowdRadius;
        this.crowdThreshold = other.crowdThreshold;
        this.hostilePlayerTracking = other.hostilePlayerTracking;
        this.stopUsingItemOnSwap = other.stopUsingItemOnSwap;
        this.elytraSwap = other.elytraSwap;
        this.showToggleMessage = other.showToggleMessage;
    }

    public static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("oneswap.json");
    }

    /**
     * 本次攻击实际使用的回切延迟（毫秒）。
     *
     * <p>用毫秒而不是 tick：回切不再绑在 tick 边界上，调度器在每一帧检查截止时间，
     * 实际分辨率是帧率（常见 4–16ms），比 1 tick = 50ms 细得多。</p>
     */
    public int effectiveDelayMs() {
        return pickDelay(randomizeDelay, returnDelayMs, minDelayMs, maxDelayMs);
    }

    /** 长矛路径实际使用的回切延迟（毫秒），与重锤互不影响。 */
    public int spearEffectiveDelayMs() {
        return pickDelay(spearRandomizeDelay, spearReturnDelayMs, spearMinDelayMs, spearMaxDelayMs);
    }

    private static int pickDelay(boolean randomize, int fixed, int min, int max) {
        if (!randomize) {
            return fixed;
        }
        int lo = Math.min(min, max);
        int hi = Math.max(min, max);
        return lo == hi ? lo : (int) ThreadLocalRandom.current().nextLong(lo, (long) hi + 1);
    }

    public double effectiveFallThreshold() {
        return fallThreshold > 0.0 ? fallThreshold : 1.5;
    }

    public double effectiveHighFallThreshold() {
        return Math.max(highFallThreshold, effectiveFallThreshold());
    }

    /**
     * 把旧版 tick 字段换算成毫秒（1 tick = 50ms），然后清空，避免重复换算。
     */
    private boolean migrateTicksToMillis() {
        boolean changed = false;
        if (returnDelayTicks != null) {
            returnDelayMs = ticksToMillis(returnDelayTicks);
            returnDelayTicks = null;
            changed = true;
        }
        if (minDelayTicks != null) {
            minDelayMs = ticksToMillis(minDelayTicks);
            minDelayTicks = null;
            changed = true;
        }
        if (maxDelayTicks != null) {
            maxDelayMs = ticksToMillis(maxDelayTicks);
            maxDelayTicks = null;
            changed = true;
        }
        if (changed) {
            LOGGER.info("[OneSwap] Migrated legacy tick-based timing settings to milliseconds");
        }
        return changed;
    }

    private static int ticksToMillis(int ticks) {
        return (int) Math.clamp(ticks * 50L, 0, Integer.MAX_VALUE);
    }

    /**
     * 补齐老配置文件缺失的新字段。
     *
     * <p>Gson 对「文件里没有的字段」会保留字段初始值，但显式写成 {@code null} 时会被置空，
     * 所以这里统一兜一层：模式空 → 黑名单，名单空 → 各自的默认值。</p>
     *
     */
    private void normalize() {
        if (this.spearFilterMode == null) {
            this.spearFilterMode = SpearFilterMode.BLACKLIST;
        }
        if (this.spearBlacklist == null) {
            this.spearBlacklist = new ArrayList<>(DEFAULT_SPEAR_BLACKLIST);
        }
        if (this.spearWhitelist == null) {
            this.spearWhitelist = new ArrayList<>(DEFAULT_SPEAR_WHITELIST);
        }
        // 风弹模式显式写成 null 会把枚举置空；俯角越界（手改配置文件）会算出垂直于地面的怪角度，
        // 一并收敛回 [0, 90]
        if (this.windChargeMode == null) {
            this.windChargeMode = WindChargeMode.AUTO;
        }
        windChargeAimPitch = Math.clamp(windChargeAimPitch, 0, 90);
        returnDelayMs = Math.max(0, returnDelayMs);
        minDelayMs = Math.max(0, minDelayMs);
        maxDelayMs = Math.max(0, maxDelayMs);
        spearReturnDelayMs = Math.max(0, spearReturnDelayMs);
        spearMinDelayMs = Math.max(0, spearMinDelayMs);
        spearMaxDelayMs = Math.max(0, spearMaxDelayMs);
        spearLungeIntervalMs = Math.max(0, spearLungeIntervalMs);
        takeoffHoldMs = Math.clamp(takeoffHoldMs, 50, 1000);
        takeoffMinEscortMs = Math.clamp(takeoffMinEscortMs, 0, 10000);
        takeoffDeployMs = Math.clamp(takeoffDeployMs, 0, 1000);
        if (!Double.isFinite(fallThreshold) || fallThreshold < 0.0) {
            fallThreshold = 1.5;
        }
        if (!Double.isFinite(highFallThreshold) || highFallThreshold < 0.0) {
            highFallThreshold = 3.0;
        }
        if (!Double.isFinite(crowdRadius) || crowdRadius <= 0.0) {
            crowdRadius = 8.0;
        }
        crowdThreshold = Math.max(1, crowdThreshold);
    }

    /**
     * 按版本号把老配置的默认条目升级到当前版本。
     *
     * <p>整份还是旧默认值的，直接换成新默认（条目顺序好看）；已经手动改过的，只把缺的新条目
     * 追加到末尾、把本次要移出的条目删掉，不动玩家自己加的其它规则。跑完写回当前版本号，
     * 所以这些改动只发生一次，之后玩家删掉的条目不会被每次启动又塞回来。</p>
     */
    private boolean migrateFilterDefaults(int fromVersion) {
        if (fromVersion >= FILTER_DEFAULTS_VERSION) {
            filterDefaultsVersion = fromVersion;
            return false;
        }
        if (this.spearBlacklist.equals(LEGACY_SPEAR_BLACKLIST)
                || this.spearBlacklist.equals(LEGACY2_SPEAR_BLACKLIST)
                || this.spearBlacklist.equals(LEGACY3_SPEAR_BLACKLIST)) {
            this.spearBlacklist = new ArrayList<>(DEFAULT_SPEAR_BLACKLIST);
        } else {
            for (String entry : DEFAULT_SPEAR_BLACKLIST) {
                if (!this.spearBlacklist.contains(entry)) {
                    this.spearBlacklist.add(entry);
                }
            }
        }
        this.filterDefaultsVersion = FILTER_DEFAULTS_VERSION;
        LOGGER.info("[OneSwap] Upgraded attack blacklist to v{} (swords and axes are blacklisted again; "
                + "right-click is reserved for the lunge)", FILTER_DEFAULTS_VERSION);
        return true;
    }

    /**
     * 鞘翅默认值的一次性迁移。
     *
     * <p>v1：把旧默认的「最短护航 1000 ms」改成 0（松手即收）。
     * v2：把旧默认的「长按判定 250 ms」改成 150 ms——按下到起跳原本要等 5 tick，
     * 而它后面的展翼时刻由跳跃顶点决定、压不动，所以这一项是唯一能靠调参改善的等待。</p>
     *
     * <p>只动仍然停在旧默认值的那一份。玩家自己调过（比如 500 ms 想要离地保障，
     * 或 300 ms 想让「点按只穿鞘翅」更稳）就原样保留，迁移后写回版本号，以后不再重复判断。</p>
     */
    private boolean migrateElytraDefaults(int fromVersion) {
        if (fromVersion >= ELYTRA_DEFAULTS_VERSION) {
            elytraDefaultsVersion = fromVersion;
            return false;
        }
        if (takeoffMinEscortMs == LEGACY_TAKEOFF_ESCORT_MS) {
            takeoffMinEscortMs = 0;
            LOGGER.info("[OneSwap] Takeoff minimum escort now defaults to 0 ms (release restores the offhand)");
        }
        if (takeoffHoldMs == LEGACY_TAKEOFF_HOLD_MS) {
            takeoffHoldMs = 150;
            LOGGER.info("[OneSwap] Takeoff hold threshold now defaults to 150 ms (3 ticks)");
        }
        elytraDefaultsVersion = ELYTRA_DEFAULTS_VERSION;
        // 版本号本身变了就要写回，哪怕数值没有改动，否则下次启动还会再走一遍判断
        return true;
    }

    public static void load() {
        Path file = path();
        if (Files.notExists(file)) {
            instance = new OneSwapConfig();
            return;
        }

        OneSwapConfig loaded;
        int filterVersion;
        int elytraVersion;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(reader);
            if (!root.isJsonObject()) {
                throw new JsonParseException("Expected a configuration object");
            }
            JsonElement version = root.getAsJsonObject().get("filterDefaultsVersion");
            filterVersion = version != null && version.isJsonPrimitive() ? version.getAsInt() : 0;
            JsonElement elytra = root.getAsJsonObject().get("elytraDefaultsVersion");
            elytraVersion = elytra != null && elytra.isJsonPrimitive() ? elytra.getAsInt() : 0;
            loaded = GSON.fromJson(root, OneSwapConfig.class);
        } catch (IOException | JsonParseException | NumberFormatException e) {
            LOGGER.warn("[OneSwap] Failed to read {}; using defaults for this session", file, e);
            instance = new OneSwapConfig();
            return;
        }

        instance = loaded;
        loaded.normalize();
        boolean timingMigrated = loaded.migrateTicksToMillis();
        boolean filterMigrated = loaded.migrateFilterDefaults(filterVersion);
        boolean elytraMigrated = loaded.migrateElytraDefaults(elytraVersion);
        if (timingMigrated || filterMigrated || elytraMigrated) {
            loaded.save();
        }
    }

    public void save() {
        Path file = path();
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), "oneswap-", ".tmp");
            try {
                Files.writeString(temp, GSON.toJson(this), StandardCharsets.UTF_8);
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            LOGGER.warn("[OneSwap] Failed to write config", e);
        }
    }
}
