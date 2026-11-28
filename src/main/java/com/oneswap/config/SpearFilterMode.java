package com.oneswap.config;

/**
 * 长矛秒切的触发名单模式。
 *
 * <p>对应 Tweakermore 的 {@code restriction_type}（none / whitelist / blacklist），
 * 但这里只保留两种：长矛秒切不需要「无」——关掉 {@link OneSwapConfig#spearSwap} 就是「无」。</p>
 */
public enum SpearFilterMode {
    /** 名单里的物品<b>不</b>触发前刺。默认就是它，默认条目为矛/剑/斧/锤。 */
    BLACKLIST("oneswap.gui.filter.blacklist"),
    /** 只有名单里的物品才触发。默认只有空手。 */
    WHITELIST("oneswap.gui.filter.whitelist");

    private final String labelKey;

    SpearFilterMode(String labelKey) {
        this.labelKey = labelKey;
    }

    public String labelKey() {
        return this.labelKey;
    }

    /** 点一下切换的模式。 */
    public SpearFilterMode next() {
        return this == BLACKLIST ? WHITELIST : BLACKLIST;
    }
}
