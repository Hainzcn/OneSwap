package com.oneswap.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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

    /**
     * 重锤路径的总开关，只影响剑/斧 → 锤这一段，与长矛路径互不牵连。
     *
     * <p>关掉后：剑/斧单击不再切锤，重锤页其余各项留在原地不生效；长矛页的秒切突进照常，
     * 且「锤优先」的抢占判定也一并失效（不会再拦着前刺）。</p>
     */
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

    /**
     * 突进冷却重置：把突进从「手上武器的蓄力」里摘出来。左右键共用这一个开关。
     *
     * <p><b>开启（绕过）</b>：同一 tick 内换矛就打出去，突进不再消耗 {@code ticksSinceLastAttack}
     * （打完还原），节奏完全由 {@link #spearLungeIntervalMs} 控制，调到 0 就是完全没有间隔——
     * 只要点得到就能一直突进。</p>
     *
     * <p><b>关闭（原始）</b>：回归原版那条蓄力条，突进也照原版把 {@code ticksSinceLastAttack} 归零，
     * 冷却条真的会掉。预备状态下手上是空手，所以这里天然读到 4.0（5 tick 一发）；
     * 手持什么就按什么的攻速算，不需要额外换算。这就是「空手骗冷却」——
     * 与手动切到空手、等满 5 tick 再按下去完全等价。</p>
     *
     * <p>两道门禁都排在换槽之前：冷却没到就吞掉点击，<b>一格都不切</b>。高频连点不会变成
     * 一串空换槽，也不会因为反复切换把节奏拖慢。</p>
     */
    public boolean spearResetLungeCooldown = true;

    /**
     * 两次突进之间的最短间隔（毫秒），默认 250ms ≈ 5 tick。
     *
     * <p><b>右键突进始终使用它</b>；左键在 {@link #spearResetLungeCooldown} 开启时使用。
     * 0 表示不限（每 tick 都能突进）。</p>
     *
     * <p>突进是长矛的动作，冷却本来该按长矛算；但秒切是在同一个 tick 内把矛换上手再打出去的，
     * 而 {@code ATTACK_SPEED} 属性要等这个 tick 的实体更新才刷新，所以原版蓄力门禁读到的是
     * <b>手上那把剑/斧</b>的攻速——斧 1.0 攻速要等 20 tick，突进就被卡成了斧的节奏。这里改成
     * 完全由自己计时的间隔，与手上武器的攻速解耦。</p>
     *
     * <p>250ms 是「空手」的攻速（4.0 → 5 tick）对应的满蓄力时间，也就是这套秒切理论上能做到的最快节奏。</p>
     */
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

    /**
     * 选锤范围：只按快捷栏挑，还是把快捷栏与主背包放在一起全局择优。
     *
     * <p><b>开启（默认）</b>：先只在快捷栏 0-8 里按评分挑一把，挑到就用，主背包不参与比较；
     * 快捷栏里一把锤都没有时，才在 {@link #inventoryMaceSwap} 开启的前提下继续到主背包 9-35 里挑。
     * 此时「快捷栏里那把」永远赢，哪怕背包里那把附魔更好——这是「不动物品」这条成本优先。</p>
     *
     * <p><b>关闭</b>：把 0-35 放在一起打分，取最高分那一把；同分取槽号小的（快捷栏天然占优，
     * 因为它是先被遍历到的那一侧）。此时背包里更好的锤会被真的换上来。</p>
     *
     * <p>两者都以 {@link #inventoryMaceSwap} 为前置：它关掉时根本不允许动物品，本项无论开还是关
     * 都退化成「只看快捷栏，没有就不切」。判定见
     * {@link com.oneswap.core.WeaponScanner#findMaceForSwap}。</p>
     */
    public boolean preferHotbarMace = true;

    /**
     * 长矛秒切：单击时先切到快捷栏里的长矛，让这一次点击走前刺（触发突进附魔），再切回原武器。
     *
     * <p>左键与右键两条入口用的是同一套实现（{@link com.oneswap.core.SwapController#tryLunge}）：
     * 左键走 {@code doAttack}，右键走 {@code doItemUse}，两边都是「取消原版、自己发 STAB」，
     * 只有这样才绕得开原版那道「按手上武器攻速算蓄力」的门禁。是否命中实体不影响触发。</p>
     *
     * <p>与重锤路径相互独立：不受 {@link #onlySwapWhenFalling} 限制（突进在地面也能用），
     * 回切延迟也用自己的 {@link #spearReturnDelayMs} 一套，节奏由 {@link #spearResetLungeCooldown}
     * 与 {@link #spearLungeIntervalMs} 共同决定。</p>
     *
     * <p>还受触发名单约束：只有 {@link com.oneswap.core.TriggerFilter} 放行的手持物才会换成长矛。
     * 默认黑名单排除了矛/锤/剑/斧/镐/铲/锄/木棍，所以手持剑/斧单击左键<b>不会</b>突进——
     * 那是右键的活（{@link #spearRightClick}）。</p>
     */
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
     * 判定细节见 {@link com.oneswap.core.SwapController#tryLunge}。</p>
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
     * 鞘翅起跳助推：穿着鞘翅站在地面（或正在上升）时长按鞘翅键，副手先换好烟花并持续右键使用，
     * 一跳起来滑翔就能立刻吃到推力，第一发打出去之后转为 {@link #glideFirework} 的护航节奏。
     *
     * <p>为什么要提前：从起跳到滑翔再到打出一发，手动操作总有半秒以上的空档，这段正是高度掉得
     * 最快的时段。这里把「副手换烟花」和「按住右键」都提前到起跳之前完成，玩家只需要跳、按空格。</p>
     *
     * <p>长按判定见 {@link com.oneswap.core.GlideFirework}：要按住约 0.4 秒才进入助推，
     * 免得每次换鞘翅（同一个键）都顺带动一下副手。松开鞘翅键立刻把副手原物换回来。</p>
     */
    public boolean glideBoost = true;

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

    /**
     * 判定「高空砸击」的跌落高度。
     *
     * <p>跌距落在 {@code (fallThreshold, highFallThreshold)} 之间时，这一发能砸出暴击但加成不大，
     * 评分按「风爆优先」——风爆把玩家弹回空中，下一发才轮到密度锤上场。
     * 达到这个高度之后改按实际伤害择优，不再无条件偏向风爆。</p>
     *
     * <p>默认 3.0 不是随便取的：原版砸击基础加成的斜率在 3 格处从每格 4.0 掉到每格 2.0
     * （见 {@code MaceItem#getBonusAttackDamage}），越往上加成的边际收益越低，密度的线性增长
     * 这时才开始占上风。注意这个分界只管「要不要保连击」，具体选哪把锤仍由护甲、血量算出的
     * 实际伤害决定。</p>
     *
     * <p>面对血量极厚的目标时，一次砸击远远不够，这时整段过程更像「用风爆维持高度、用密度做输出」，
     * 所以两档用的是不同的主力附魔，而不是把两者加权相加。判定见
     * {@link com.oneswap.core.WeaponScanner#maceState}。</p>
     */
    public double highFallThreshold = 3.0;

    /**
     * 群怪判定总开关。
     *
     * <p>打开后，秒切会数一次身边有多少敌对生物（{@link com.oneswap.core.ThreatTracker}）：
     * 达到设定的阈值就算「身处怪群」，这种场面下优先保风爆滞空，
     * 而不是砸死眼前这一只——滞空期间近战怪够不到你，落地却被 N 只同时打。</p>
     *
     * <p>关掉时既不做半径扫描，也不收伤害包记账，已攒的状态当场清空，
     * 行为退回到纯单体最优，运行期开销是零。</p>
     */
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
            return Math.max(0, fixed);
        }
        int lo = Math.max(0, Math.min(min, max));
        int hi = Math.max(0, Math.max(min, max));
        return lo == hi ? lo : ThreadLocalRandom.current().nextInt(lo, hi + 1);
    }

    /**
     * 把旧版 tick 字段换算成毫秒（1 tick = 50ms），然后清空，避免重复换算。
     */
    private void migrateTicksToMillis() {
        boolean changed = false;
        if (returnDelayTicks != null) {
            returnDelayMs = Math.max(0, returnDelayTicks * 50);
            returnDelayTicks = null;
            changed = true;
        }
        if (minDelayTicks != null) {
            minDelayMs = Math.max(0, minDelayTicks * 50);
            minDelayTicks = null;
            changed = true;
        }
        if (maxDelayTicks != null) {
            maxDelayMs = Math.max(0, maxDelayTicks * 50);
            maxDelayTicks = null;
            changed = true;
        }
        if (changed) {
            LOGGER.info("[OneSwap] Migrated legacy tick-based timing settings to milliseconds");
        }
    }

    /**
     * 补齐老配置文件缺失的新字段。
     *
     * <p>Gson 对「文件里没有的字段」会保留字段初始值，但显式写成 {@code null} 时会被置空，
     * 所以这里统一兜一层：模式空 → 黑名单，名单空 → 各自的默认值。</p>
     *
     * @param fromVersion 配置文件里写的名单版本；0 表示旧版没写这个字段
     */
    private void normalize(int fromVersion) {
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
        this.windChargeAimPitch = Math.max(0, Math.min(90, this.windChargeAimPitch));
        migrateFilterDefaults(fromVersion);
    }

    /**
     * 按版本号把老配置的默认条目升级到当前版本。
     *
     * <p>整份还是旧默认值的，直接换成新默认（条目顺序好看）；已经手动改过的，只把缺的新条目
     * 追加到末尾、把本次要移出的条目删掉，不动玩家自己加的其它规则。跑完写回当前版本号，
     * 所以这些改动只发生一次，之后玩家删掉的条目不会被每次启动又塞回来。</p>
     */
    private void migrateFilterDefaults(int fromVersion) {
        if (fromVersion >= FILTER_DEFAULTS_VERSION) {
            this.filterDefaultsVersion = FILTER_DEFAULTS_VERSION;
            return;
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
    }

    public static void load() {
        OneSwapConfig loaded = null;
        int filterVersion = 0;
        Path file = path();
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                JsonElement root = JsonParser.parseReader(reader);
                if (root != null && root.isJsonObject()) {
                    // 只能看原始 JSON 判断字段在不在：Gson 反序列化时，文件里缺的字段会保留
                    // 字段初始化值，跟「文件里就写着这个值」完全分不出来
                    JsonElement version = root.getAsJsonObject().get("filterDefaultsVersion");
                    filterVersion = version != null && version.isJsonPrimitive() ? version.getAsInt() : 0;
                }
                loaded = GSON.fromJson(root, OneSwapConfig.class);
            } catch (Exception e) {
                LOGGER.warn("[OneSwap] Failed to read config, falling back to defaults", e);
            }
        }
        instance = loaded != null ? loaded : new OneSwapConfig();
        instance.migrateTicksToMillis();
        instance.normalize(filterVersion);
        instance.save();
    }

    public void save() {
        try {
            Path file = path();
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("[OneSwap] Failed to write config", e);
        }
    }
}
