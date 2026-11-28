package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.SpearFilterMode;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.util.Identifier;

import java.util.List;

/**
 * 长矛秒切的触发名单判定。
 *
 * <p>名单条目支持三种写法（比 Tweakermore 的纯物品 id 多一层标签解析，否则「默认禁用所有剑/斧/矛」
 * 得枚举几十个 id）：</p>
 *
 * <ul>
 *   <li>{@code minecraft:diamond_sword} —— 精确物品；省略命名空间时按 {@code minecraft:} 处理；</li>
 *   <li>{@code #minecraft:swords} —— 物品标签，与 {@link WeaponScanner#kindOf} 用的是同一套 tag；</li>
 *   <li>{@code *} —— 匹配一切；{@code minecraft:air} 就是空手（空栈的 {@code getItem()} 为 AIR）。</li>
 * </ul>
 */
public final class TriggerFilter {
    private TriggerFilter() {
    }

    /** 这一次左键单击是否允许换成长矛打前刺。 */
    public static boolean allows(ItemStack stack) {
        OneSwapConfig cfg = OneSwapConfig.get();
        boolean listed = matches(stack, cfg.activeSpearFilter());
        return cfg.spearFilterMode == SpearFilterMode.WHITELIST ? listed : !listed;
    }

    /** 物品是否命中名单里的任一条目。 */
    public static boolean matches(ItemStack stack, List<String> entries) {
        if (entries == null || entries.isEmpty()) {
            return false;
        }
        String id = idOf(stack);
        for (String raw : entries) {
            if (raw == null) {
                continue;
            }
            String entry = raw.trim();
            if (entry.isEmpty()) {
                continue;
            }
            if (entry.startsWith("#")) {
                Identifier tagId = Identifier.tryParse(entry.substring(1));
                if (tagId != null && stack.isIn(TagKey.of(RegistryKeys.ITEM, tagId))) {
                    return true;
                }
            } else if ("*".equals(entry)) {
                return true;
            } else {
                String wanted = normalize(entry);
                if (wanted != null && wanted.equals(id)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 物品 id，空手返回 {@code minecraft:air}。 */
    public static String idOf(ItemStack stack) {
        if (stack == null) {
            return "minecraft:air";
        }
        return Registries.ITEM.getId(stack.getItem()).toString();
    }

    /**
     * 条目语法是否合法，用于编辑界面把打错的条目标红。
     *
     * <p>只查语法（能不能解析成 id / 标签），不查物品是否真实存在——那需要服务端注册表，
     * 而且资源包/模组可以随时加物品。空串算「还没填」，不算错。</p>
     */
    public static boolean isValidEntry(String entry) {
        if (entry == null) {
            return true;
        }
        String text = entry.trim();
        if (text.isEmpty() || "*".equals(text)) {
            return true;
        }
        if (text.startsWith("#")) {
            return text.length() > 1 && Identifier.tryParse(text.substring(1)) != null;
        }
        return normalize(text) != null;
    }

    /** 补全命名空间并规范化，非法 id 返回 null。 */
    public static String normalize(String entry) {
        String text = entry.trim();
        if (text.isEmpty()) {
            return null;
        }
        Identifier id = text.indexOf(':') >= 0
                ? Identifier.tryParse(text)
                : Identifier.tryParse("minecraft:" + text);
        return id == null ? null : id.toString();
    }
}
