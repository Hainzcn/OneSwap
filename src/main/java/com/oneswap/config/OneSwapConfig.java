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
     */
    public boolean spearSwap = true;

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
