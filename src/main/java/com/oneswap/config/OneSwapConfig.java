package com.oneswap.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
     * 长矛秒切：左键单击时先切到快捷栏里的长矛，让这一次点击走前刺（触发突进附魔），再切回原武器。
     *
     * <p>只作用于左键单击（{@code doAttack} → {@code attackWithPiercingWeapon}）。
     * 右键长按端枪（{@code kinetic_weapon}）不会触发；是否命中实体也不影响触发。</p>
     *
     * <p>与重锤路径相互独立：不受 {@link #onlySwapWhenFalling} 限制（突进在地面也能用），
     * 回切延迟也用自己的 {@link #spearReturnDelayMs} 一套。</p>
     *
     * <p>还受触发名单约束：只有 {@link com.oneswap.core.TriggerFilter} 放行的手持物才会换成长矛。
     * 默认黑名单已排除矛/剑/斧/锤，所以手持这四类单击左键不会变成前刺。</p>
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

    // ── 长矛秒切的触发名单 ───────────────────────────────────────
    /** 空手的物品 id。空栈的 getItem() 就是 AIR，所以名单里可以直接用这个 id 表示「空手」。 */
    public static final String EMPTY_HAND_ID = "minecraft:air";
    /** 默认黑名单：只排除矛、剑、斧、锤这四类，其余物品照常可触发。 */
    private static final List<String> DEFAULT_SPEAR_BLACKLIST = List.of(
            "#minecraft:spears", "#minecraft:swords", "#minecraft:axes", "minecraft:mace");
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

    /** 判定“正在下落”所需的最小跌落高度，同时用于触发门禁与风爆锤/破甲锤的选择。 */
    public double fallThreshold = 1.5;

    /** 换槽时中断正在使用的物品（拉弓、举盾），避免动作卡住。 */
    public boolean stopUsingItemOnSwap = true;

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
        this.spearSwap = other.spearSwap;
        this.inventorySpearSwap = other.inventorySpearSwap;
        this.spearReturnDelayMs = other.spearReturnDelayMs;
        this.spearRandomizeDelay = other.spearRandomizeDelay;
        this.spearMinDelayMs = other.spearMinDelayMs;
        this.spearMaxDelayMs = other.spearMaxDelayMs;
        this.spearFilterMode = other.spearFilterMode;
        this.spearBlacklist = new ArrayList<>(other.spearBlacklist);
        this.spearWhitelist = new ArrayList<>(other.spearWhitelist);
        this.fallThreshold = other.fallThreshold;
        this.stopUsingItemOnSwap = other.stopUsingItemOnSwap;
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
            LOGGER.info("[OneSwap] 旧版 tick 配置已换算为毫秒");
        }
    }

    /**
     * 补齐老配置文件缺失的新字段。
     *
     * <p>Gson 对「文件里没有的字段」会保留字段初始值，但显式写成 {@code null} 时会被置空，
     * 所以这里统一兜一层：模式空 → 黑名单，名单空 → 各自的默认值。</p>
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
    }

    public static void load() {
        OneSwapConfig loaded = null;
        Path file = path();
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                loaded = GSON.fromJson(reader, OneSwapConfig.class);
            } catch (Exception e) {
                LOGGER.warn("[OneSwap] 配置读取失败，回退到默认值", e);
            }
        }
        instance = loaded != null ? loaded : new OneSwapConfig();
        instance.migrateTicksToMillis();
        instance.normalize();
        instance.save();
    }

    public void save() {
        try {
            Path file = path();
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("[OneSwap] 配置写入失败", e);
        }
    }
}
