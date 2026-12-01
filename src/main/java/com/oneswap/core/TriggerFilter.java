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

/** 匹配长矛左键触发名单。配置编辑器与攻击处理共用条目语法。 */
public final class TriggerFilter {
    @FunctionalInterface
    private interface Rule {
        boolean matches(ItemStack stack, Identifier item);
    }

    private static final Rule IGNORE_ENTRY = (stack, item) -> false;

    private record CompiledFilter(List<String> entries, List<Rule> rules) {
        static CompiledFilter of(List<String> entries) {
            return new CompiledFilter(new ArrayList<>(entries),
                    entries.stream().map(TriggerFilter::parseEntry).filter(rule -> rule != null && rule != IGNORE_ENTRY).toList());
        }
    }

    private static CompiledFilter activeFilter = CompiledFilter.of(List.of());

    private TriggerFilter() {
    }

    static boolean allows(ItemStack stack) {
        OneSwapConfig cfg = OneSwapConfig.get();
        List<String> entries = cfg.activeSpearFilter();
        if (!activeFilter.entries().equals(entries)) {
            activeFilter = CompiledFilter.of(entries);
        }
        Identifier item = Registries.ITEM.getId(stack.getItem());
        boolean listed = activeFilter.rules().stream().anyMatch(rule -> rule.matches(stack, item));
        return cfg.spearFilterMode == SpearFilterMode.WHITELIST ? listed : !listed;
    }

    public static boolean isValidEntry(String entry) {
        return parseEntry(entry) != null;
    }

    /** 空行可保存但不参与匹配，非法条目由编辑器标记。 */
    private static Rule parseEntry(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return IGNORE_ENTRY;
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
