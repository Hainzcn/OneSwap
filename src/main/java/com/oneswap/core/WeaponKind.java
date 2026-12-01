package com.oneswap.core;

/**
 * 主手武器的大类。判定顺序：锤 → 长矛 → 剑/斧标签。
 */
public enum WeaponKind {
    SWORD,
    AXE,
    MACE,
    SPEAR,
    OTHER;

    boolean isSwordOrAxe() {
        return this == SWORD || this == AXE;
    }
}
