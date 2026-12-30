package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.SpearFilterMode;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 长矛左键触发名单。
 *
 * <p>条目语法：{@code minecraft:x} / {@code #minecraft:x} / {@code *}；空行可保存但不参与匹配。
 * 配置编辑器与攻击处理共用同一套解析。</p>
 */
public final class TriggerFilter {
    @FunctionalInterface
    private interface Rule {
        boolean matches(ItemStack stack, Identifier item);
    }

    private record Compiled(List<String> entries, List<Rule> rules) {
        static Compiled of(List<String> entries) {
            return new Compiled(new ArrayList<>(entries),
                    entries.stream().map(TriggerFilter::compile).filter(Objects::nonNull).toList());
        }
    }

    private static Compiled active = Compiled.of(List.of());

    private TriggerFilter() {
    }

    static boolean allows(ItemStack stack) {
        OneSwapConfig cfg = OneSwapConfig.get();
        List<String> entries = cfg.activeSpearFilter();
        if (!active.entries().equals(entries)) {
            active = Compiled.of(entries);
        }
        Identifier item = Registries.ITEM.getId(stack.getItem());
        boolean listed = active.rules().stream().anyMatch(rule -> rule.matches(stack, item));
        return cfg.spearFilterMode == SpearFilterMode.WHITELIST ? listed : !listed;
    }

    public static boolean isValidEntry(String entry) {
        String text = entry == null ? "" : entry.strip();
        return text.isEmpty() || compile(text) != null;
    }

    /** 空行返回 null（不参与匹配）；语法错误同样返回 null，由编辑器标红。 */
    private static Rule compile(String text) {
        if (text.isEmpty()) {
            return null;
        }
        if ("*".equals(text)) {
            return (stack, item) -> true;
        }
        if (text.startsWith("#")) {
            Identifier id = text.length() > 1 ? Identifier.tryParse(text.substring(1)) : null;
            if (id == null) {
                return null;
            }
            var tag = TagKey.of(RegistryKeys.ITEM, id);
            return (stack, item) -> stack.isIn(tag);
        }
        Identifier id = Identifier.tryParse(text);
        return id == null ? null : (stack, item) -> id.equals(item);
    }
}
