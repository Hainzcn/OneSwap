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

/**
 * 纯 JSON 配置，不依赖 Cloth Config / Mod Menu，减少运行期依赖。
 * 文件位置：.minecraft/config/oneswap.json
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

    /** 回切延迟，单位 tick（1 tick = 50ms）。0 表示攻击方法返回时立即切回。 */
    public int returnDelayTicks = 0;

    /** 判定“正在下落”所需的最小跌落高度，用于选择风爆锤/破甲锤。 */
    public double fallThreshold = 1.5;

    /** 换槽时中断正在使用的物品（拉弓、举盾），避免动作卡住。 */
    public boolean stopUsingItemOnSwap = true;

    /** 聊天栏 / 快捷栏提示。 */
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
