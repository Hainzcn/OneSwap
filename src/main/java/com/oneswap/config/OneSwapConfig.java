package com.oneswap.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;
import com.oneswap.OneSwapClient;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 纯 JSON 配置，不依赖 Cloth Config / Mod Menu，减少运行期依赖。
 * 文件位置：&lt;游戏目录&gt;/config/oneswap.json
 */
public final class OneSwapConfig {
    private static final Logger LOGGER = OneSwapClient.LOGGER;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static OneSwapConfig instance;

    /** 总开关，对应按键（默认 P）。 */
    public boolean enabled = true;

    public boolean cheatsEnabled = false;
    public boolean hudEnabled = true;
    public boolean maceGuide = true;
    public int maceLeadMs = 200;
    public boolean pearlGuide = true;
    public boolean arrowGuide = true;
    public boolean aimHeat = false;
    public boolean aimTrail = true;
    public int aimWidth = 10;
    public int aimThickness = 1;
    public boolean redThroughWalls = false;
    public boolean aimAssist = false;
    public boolean assistDetach = false;
    public boolean assistKeyRequired = true;
    public int assistAngle = 5;
    public boolean aimStats = false;
    public boolean targetTrail = false;
    public boolean projectileTrail = false;
    public boolean targetHealth = false;
    public boolean airLanding = false;
    public boolean pearlLanding = false;
    public boolean threatAwareness = true;
    public boolean incomingAim = false;
    public boolean incomingPaths = false;
    public boolean dangerWarning = false;
    public boolean combatForecast = false;
    public int heatOpacity = 75;
    public int aimSmoothing = 50;
    public boolean landingGuide = true;
    public boolean enemyMarks = true;
    public List<String> markerBlacklist = new ArrayList<>();
    public List<String> markerWhitelist = new ArrayList<>();
    public boolean markerOnly = false;
    public boolean hideTeammates = false;
    public boolean ignorePets = false;
    public boolean ignorePassive = false;
    public boolean targetLock = true;
    public int secondaryCount = 3;
    public int markerView = 85;

    public boolean hudActive() {
        return enabled && hudEnabled;
    }

    public boolean showAimHeat() {
        return hudActive() && aimHeat && heatOpacity > 0;
    }

    public boolean showHiddenEnemies() {
        return hudActive() && cheatsActive() && redThroughWalls;
    }

    public boolean jitterEnabled = true;
    public int utilityDelayMs = 0;
    public int utilityMinDelayMs = 0;
    public int utilityMaxDelayMs = 60;

    public boolean cheatsActive() {
        return enabled && cheatsEnabled;
    }

    public boolean assistActive(boolean keyDown) {
        return cheatsActive() && hudEnabled && aimAssist && (!assistKeyRequired || keyDown);
    }

    public boolean canAssistDetach(boolean keyDown) {
        return assistActive(keyDown) && assistDetach && elytraSwap;
    }

    public boolean autoWindCharge() {
        return cheatsActive() && windChargeThrow && windChargeMode == WindChargeMode.AUTO;
    }

    public boolean autoPearlCatch() {
        return cheatsActive() && pearlCatch;
    }

    public boolean autoSlam() {
        return cheatsActive() && shieldSlam;
    }

    public boolean resetLungeCharge() {
        return cheatsActive() && spearResetLungeCooldown;
    }

    public boolean directionalLunge() {
        return cheatsActive() && spearDirectionalLunge;
    }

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

    /** 举盾目标优先出斧，追加攻击还需通过 {@link #autoSlam()}。 */
    public boolean shieldSlam = true;

    /** 0 表示在同一客户端 tick 内攻击两次。 */
    public int stunSlamDelayTicks = 1;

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

    /** 仅在允许恢复攻击计时时使用，单位毫秒。 */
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

    /** 长矛秒切开关；左键与右键触发条件由 {@link com.oneswap.core.SwapController} 分别处理。 */
    public boolean spearSwap = true;

    /**
     * 快捷栏没有长矛时，允许把主背包里的长矛交换上来完成秒切。
     *
     * <p>会产生真实的物品移动，因此前刺包发出后立刻原路换回，不受回切延迟与抖动影响。</p>
     */
    public boolean inventorySpearSwap = true;

    /**
     * 手持剑/斧时按住右键进入「预备」：主手临时换成空手，松开换回原武器。
     *
     * <p>预备期间左键就是一次突进——手上真的是空手，原版蓄力门禁只要求 5 tick。
     * 剑/斧在默认黑名单里，所以右键预备是它们唯一的突进入口；副手有右键用途或准星对着
     * 方块时让路，见 {@link com.oneswap.core.SwapController}。</p>
     */
    public boolean spearRightClick = true;

    /**
     * 八向突进：按 WASD 决定突进方向，而不只看视角。
     *
     * <p>W / S / A / D 各对应视角的前、后、左、右（0 / 180 / -90 / 90 度），相邻两键取中间的
     * 45 度（前左、前右、后左、后右），相反两键互相抵消后回到视角朝向。服务端朝向在 STAB
     * 包前临时加上这个偏移、包后立刻改回，所以这一 tick 的移动结算仍按原朝向。冲量方向取
     * {@code yaw}（同 tick 就生效），突刺射线取 {@code headYaw}（晚一 tick），因此判定仍留在
     * 原视角方向，见 {@code docs/combat-swap.md}。</p>
     */
    public boolean spearDirectionalLunge = true;

    /**
     * 滑翔烟花护航：滑翔中手持剑/斧按住右键，副手临时换成烟花并按飞行时间续发。
     *
     * <p>开启后这个状态下的右键不再走 {@link #spearRightClick} 的预备。间隔取烟花自己的
     * 飞行时间，松开右键把副手原物换回，见 {@link com.oneswap.core.GlideFirework}。</p>
     */
    public boolean glideFirework = true;

    /** 起飞流程附带的烟花护航。关掉不影响起跳与展翼，只是不碰副手。 */
    public boolean glideBoost = true;

    /**
     * F 键一键起飞：点按穿上鞘翅，长按起跳、展翼并接烟花护航。
     *
     * <p>点按与长按只决定收尾，起点永远是「先穿好鞘翅」；起跳与展翼由
     * {@link com.oneswap.core.TakeoffSequence} 按原版跳跃物理推进。</p>
     */
    public boolean takeoff = true;

    /**
     * 起飞之后的按键语义：切换（默认，与加入模式时一致）或长按。
     *
     * <p>长按模式里松手会立刻换回胸甲 / 脱下鞘翅；滑翔中重新按下疾跑键可把本次锁定，
     * 松手不再切回，见 {@link com.oneswap.core.TakeoffSequence}。点按只穿鞘翅在两模式下相同。</p>
     */
    public TakeoffMode takeoffMode = TakeoffMode.TOGGLE;

    /** 长按判定（毫秒）：按住超过这个时间才起跳，短按只穿鞘翅。1 tick = 50ms。 */
    public int takeoffHoldMs = 150;

    /**
     * 起跳后多久展翼（毫秒，默认 100 ms = 2 tick）。只约束从地面起跳那一段。
     *
     * <p>展翼取「这一项到点」和「竖直速度转负（顶点）」先到的那个，所以它不再是压不动的下限：
     * 调小就早展翼，护航火箭会补回高度；调回 300 ms 就等顶点展翼，跳得最高（无护航时更划算）。</p>
     */
    public int takeoffDeployMs = 100;

    /** 起跳后最短护航（毫秒）：默认 0，松手即收。 */
    public int takeoffMinEscortMs = 0;

    /** 风弹一键投掷（默认按键 C）：切到快捷栏风弹、朝配置角度投出，再切回原槽。 */
    public boolean windChargeThrow = true;

    /**
     * 投掷模式：手动用玩家视角，自动使用临时俯角 {@link #windChargeAimPitch}，
     * 两者都不动镜头。
     */
    public WindChargeMode windChargeMode = WindChargeMode.AUTO;

    /** 自动模式的投掷俯角，单位度。90 是正下方，推力全部向上。 */
    public int windChargeAimPitch = 90;

    /** 投掷后是否切回原来那一格。关掉会停在风弹那一格，方便连投。 */
    public boolean windChargeReturnSlot = true;

    /** 末影珍珠一键投掷（默认按键 X）：切到快捷栏珍珠、按玩家视角投出，再切回原槽。 */
    public boolean pearlThrow = true;

    /**
     * 珍珠风弹（默认按键 Z）：向正上方抛出珍珠，延迟若干 tick 再抛出风弹。
     *
     * <p>两发都在主手交互期间使用临时朝向（珍珠只改俯角，风弹在两轴都可能改写），与风弹的
     * 投掷模式无关；也不受 {@link #windChargeThrow} 影响，这条路径自己决定角度与顺序。</p>
     */
    public boolean pearlCatch = true;
    public boolean autoTotem = false;
    public boolean smartOffhand = false;
    public boolean smartTotem = true;
    public boolean smartShield = true;
    public boolean smartFirework = true;
    public int smartLowHealth = 8;
    public int smartRecoverHealth = 14;

    public boolean smartActive() {
        return cheatsActive() && smartOffhand;
    }

    public boolean autoRefill() {
        return cheatsActive() && autoTotem;
    }

    public LandingMode landingMode = LandingMode.OFF;
    public int landingMinFall = 6;

    public boolean autoLanding() {
        return cheatsActive() && landingMode != LandingMode.OFF;
    }

    public boolean diagonalPearl = true;
    public int diagonalHeight = 12;

    public boolean autoDiagonalPearl() {
        return cheatsActive() && diagonalPearl;
    }

    /** 仅在竖直连招从地面起手时生效，珍珠继承起跳位移。 */
    public boolean pearlCatchAutoJump = true;

    /** 珍珠与风弹之间的间隔（tick）：决定爆风落在珍珠上升段的哪一段。 */
    public int pearlCatchDelayTicks = 2;

    /**
     * 珍珠风弹是否按珍珠的实际漂移瞄准。
     *
     * <p>珍珠出手时原版会给它三个轴各一份随机初动量，水平分量在服务端生成实体时就写死了，
     * 客户端改不掉。打开时读客户端那颗珍珠的速度、外推相遇点，再把风弹瞄过去，把漂移
     * 抵消在朝向里；关掉就是纯竖直向上。</p>
     */
    public boolean pearlCatchAimTrack = true;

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
     * 2 = 「起飞长按判定」由 250 ms 改为 150 ms（3 tick，原来按下到起跳要等 5 tick）；
     * 3 = 「起跳后展翼延时」由 300 ms 改为 100 ms（2 tick，不再强制等跳跃顶点）。</p>
     */
    public static final int ELYTRA_DEFAULTS_VERSION = 3;

    /** 旧版「起跳后最短护航」的默认值，迁移时用来区分「没改过」和「手动设过」。 */
    private static final int LEGACY_TAKEOFF_ESCORT_MS = 1000;

    /** 旧版「起飞长按判定」的默认值，同上。 */
    private static final int LEGACY_TAKEOFF_HOLD_MS = 250;

    /** 旧版「起跳后展翼延时」的默认值，同上。 */
    private static final int LEGACY_TAKEOFF_DEPLOY_MS = 300;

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

    public static List<String> filterEntries(List<String> entries) {
        List<String> result = new ArrayList<>();
        for (String entry : entries) {
            if (entry != null && !entry.isBlank()) {
                result.add(entry.strip());
            }
        }
        return result;
    }

    /** 未安装的模组实体仍保留注册 ID，避免跨整合包使用同一配置时丢失条目。 */
    public static List<String> markerEntries(List<String> entries) {
        if (entries == null) return new ArrayList<>();
        var result = new LinkedHashSet<String>();
        for (String entry : filterEntries(entries)) {
            var id = Identifier.tryParse(entry);
            result.add(id == null ? entry : id.toString());
        }
        return new ArrayList<>(result);
    }

    /** 当前生效的名单。{@link #normalize()} 保证两份名单都不为 null。 */
    public List<String> activeSpearFilter() {
        return this.spearFilterMode == SpearFilterMode.WHITELIST ? this.spearWhitelist : this.spearBlacklist;
    }

    /** 判定「正在下落」所需的最小跌落高度。 */
    public double fallThreshold = 1.5;

    /** 高空判定阈值：低于它优先风爆连击，达到后按实际伤害选择。 */
    public double highFallThreshold = 3.0;

    /** 启用群怪感知后，围攻时优先风爆滞空；关闭时不维护威胁状态。 */
    public boolean crowdAwareness = true;

    /** 群怪判定的半径（格），以玩家碰撞箱为中心。 */
    public double crowdRadius = 8.0;

    /** 群怪判定的阈值：半径内敌对生物数达到这个值就算身处怪群。 */
    public int crowdThreshold = 2;

    /** 围攻判断与 HUD 共用玩家伤害记录，手动标记不计入围攻。 */
    public boolean hostilePlayerTracking = false;

    /** 换槽时中断正在使用的物品（拉弓、举盾），避免动作卡住。 */
    public boolean stopUsingItemOnSwap = true;

    /** 胸甲槽快捷操作，F 穿上鞘翅，R 脱下。 */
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
     * 一份全默认值的配置，供设置页逐行取默认值用。新实例、不读盘、不写盘。
     */
    public static OneSwapConfig defaults() {
        return new OneSwapConfig();
    }

    /**
     * 整份恢复默认：替换单例（设置页的「恢复默认」按钮）。
     *
     * <p>调用方都通过 {@link #get()} 取配置，下一帧自然读到新实例；设置页在重置后重建控件，
     * 不会留下旧引用。</p>
     */
    public static void resetToDefaults() {
        instance = new OneSwapConfig();
    }

    /**
     * 是否与默认值有出入，用于决定「恢复默认」按钮亮不亮。
     *
     * <p>直接比对两边的序列化结果，新增字段不需要补比较。默认那一份恒定，只在类初始化时算一次。</p>
     */
    public boolean isModified() {
        return !GSON.toJson(this).equals(DEFAULTS_JSON);
    }

    /** 默认配置的序列化结果；声明位置必须在两个默认名单之后，实例初始化要读它们。 */
    private static final String DEFAULTS_JSON = GSON.toJson(new OneSwapConfig());

    public static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("oneswap.json");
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
        return (int) Math.clamp(ticks * 50L, 0, 500);
    }

    /**
     * 补齐老配置文件缺失的新字段。
     *
     * <p>Gson 对「文件里没有的字段」会保留字段初始值，但显式写成 {@code null} 时会被置空，
     * 所以这里统一兜一层：模式空 → 黑名单，名单空 → 各自的默认值。</p>
     */
    private void normalize() {
        markerBlacklist = markerEntries(markerBlacklist);
        markerWhitelist = markerEntries(markerWhitelist);
        if (this.spearFilterMode == null) {
            this.spearFilterMode = SpearFilterMode.BLACKLIST;
        }
        spearBlacklist = spearBlacklist == null ? defaultSpearFilter(SpearFilterMode.BLACKLIST) : filterEntries(spearBlacklist);
        spearWhitelist = spearWhitelist == null ? defaultSpearFilter(SpearFilterMode.WHITELIST) : filterEntries(spearWhitelist);
        if (this.windChargeMode == null) {
            this.windChargeMode = WindChargeMode.AUTO;
        }
        // 老配置里没有这个字段时 Gson 会保留初始值；显式写成 null 才需要兜
        if (this.takeoffMode == null) {
            this.takeoffMode = TakeoffMode.TOGGLE;
        }
        windChargeAimPitch = Math.clamp(windChargeAimPitch, 0, 90);
        if (landingMode == null) {
            landingMode = LandingMode.OFF;
        }
        secondaryCount = Math.clamp(secondaryCount, 0, 7);
        markerView = Math.clamp(markerView, 30, 100);
        assistAngle = Math.clamp(assistAngle, 1, 15);
        maceLeadMs = Math.clamp(maceLeadMs, 0, 500);
        aimWidth = Math.clamp(aimWidth, 4, 24);
        aimThickness = Math.clamp(aimThickness, 1, 3);
        aimSmoothing = Math.clamp(aimSmoothing, 0, 100);
        heatOpacity = Math.clamp(heatOpacity, 0, 100);
        landingMinFall = Math.clamp(landingMinFall, 4, 32);
        diagonalHeight = Math.clamp(diagonalHeight, 4, 24);
        pearlCatchDelayTicks = Math.clamp(pearlCatchDelayTicks, 1, 10);
        stunSlamDelayTicks = Math.clamp(stunSlamDelayTicks, 0, 5);
        smartLowHealth = Math.clamp(smartLowHealth, 1, 39);
        smartRecoverHealth = Math.clamp(smartRecoverHealth, smartLowHealth + 1, 40);
        utilityDelayMs = Math.clamp(utilityDelayMs, 0, 150);
        utilityMinDelayMs = Math.clamp(utilityMinDelayMs, 0, 150);
        utilityMaxDelayMs = Math.clamp(utilityMaxDelayMs, 0, 150);
        returnDelayMs = Math.clamp(returnDelayMs, 0, 500);
        minDelayMs = Math.clamp(minDelayMs, 0, 500);
        maxDelayMs = Math.clamp(maxDelayMs, 0, 500);
        spearReturnDelayMs = Math.clamp(spearReturnDelayMs, 0, 500);
        spearMinDelayMs = Math.clamp(spearMinDelayMs, 0, 500);
        spearMaxDelayMs = Math.clamp(spearMaxDelayMs, 0, 500);
        spearLungeIntervalMs = Math.clamp(spearLungeIntervalMs, 0, 1000);
        takeoffHoldMs = Math.clamp(takeoffHoldMs, 50, 1000);
        takeoffMinEscortMs = Math.clamp(takeoffMinEscortMs, 0, 10000);
        takeoffDeployMs = Math.clamp(takeoffDeployMs, 0, 1000);
        if (!Double.isFinite(fallThreshold) || fallThreshold < 0.0) {
            fallThreshold = 1.5;
        }
        if (!Double.isFinite(highFallThreshold) || highFallThreshold < 0.0) {
            highFallThreshold = 3.0;
        }
        // 高空阈值不得低于下落阈值，否则中间那档永远够不着
        highFallThreshold = Math.max(highFallThreshold, fallThreshold);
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
     * v2：把旧默认的「长按判定 250 ms」改成 150 ms——按下到起跳原本要等 5 tick。
     * v3：把旧默认的「展翼延时 300 ms」改成 100 ms——展翼不再强制等跳跃顶点，
     * 300 ms 从「唯一可用值」变成「想吃满纯跳跃高度时的档位」。</p>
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
        if (takeoffDeployMs == LEGACY_TAKEOFF_DEPLOY_MS) {
            takeoffDeployMs = 100;
            LOGGER.info("[OneSwap] Takeoff deploy delay now defaults to 100 ms (2 ticks, no apex wait)");
        }
        elytraDefaultsVersion = ELYTRA_DEFAULTS_VERSION;
        // 版本号本身变了就要写回，哪怕数值没有改动，否则下次启动还会再走一遍判断
        return true;
    }

    record Loaded(OneSwapConfig config, boolean migrated) {
    }

    static Loaded decode(JsonElement root) {
        if (!root.isJsonObject()) {
            throw new JsonParseException("Expected a configuration object");
        }
        JsonObject object = root.getAsJsonObject();
        OneSwapConfig loaded = GSON.fromJson(object, OneSwapConfig.class);
        JsonElement oldLanding = object.get("divePreview");
        boolean landing = oldLanding != null && oldLanding.isJsonPrimitive()
                && oldLanding.getAsJsonPrimitive().isBoolean() && !object.has("airLanding");
        if (landing) loaded.airLanding = oldLanding.getAsBoolean();
        JsonElement oldLunge = object.get("spearBackLunge");
        boolean renamed = oldLunge != null && oldLunge.isJsonPrimitive() && oldLunge.getAsJsonPrimitive().isBoolean()
                && !object.has("spearDirectionalLunge");
        if (renamed) {
            loaded.spearDirectionalLunge = oldLunge.getAsBoolean();
        }
        loaded.normalize();
        boolean timing = loaded.migrateTicksToMillis();
        boolean filter = loaded.migrateFilterDefaults(version(object, "filterDefaultsVersion"));
        boolean elytra = loaded.migrateElytraDefaults(version(object, "elytraDefaultsVersion"));
        return new Loaded(loaded, timing || filter || elytra || renamed || landing || object.has("lungePreview"));
    }

    private static int version(JsonObject object, String key) {
        JsonElement version = object.get(key);
        return version != null && version.isJsonPrimitive() ? version.getAsInt() : 0;
    }

    public static void load() {
        Path file = path();
        if (Files.notExists(file)) {
            instance = defaults();
            return;
        }
        Loaded loaded;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            loaded = decode(JsonParser.parseReader(reader));
        } catch (IOException | JsonParseException | NumberFormatException e) {
            LOGGER.warn("[OneSwap] Failed to read {}; using defaults for this session", file, e);
            instance = defaults();
            return;
        }
        instance = loaded.config();
        if (loaded.migrated()) {
            instance.save();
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
