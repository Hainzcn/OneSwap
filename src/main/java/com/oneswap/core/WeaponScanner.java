package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.tag.ItemTags;

import java.util.Map;

/**
 * 武器识别与快捷栏搜索。
 *
 * <p>识别统一走物品标签（{@link ItemTags#SWORDS} / {@link ItemTags#AXES}）加 {@link Items#MACE} 直判，
 * 这样不会被模组武器的额外属性干扰，也不需要解析 AttributeModifier。</p>
 */
public final class WeaponScanner {
    public static final int HOTBAR_SIZE = 9;

    private WeaponScanner() {
    }

    public static WeaponKind kindOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return WeaponKind.OTHER;
        }
        if (stack.isOf(Items.MACE)) {
            return WeaponKind.MACE;
        }
        if (stack.isIn(ItemTags.SWORDS)) {
            return WeaponKind.SWORD;
        }
        if (stack.isIn(ItemTags.AXES)) {
            return WeaponKind.AXE;
        }
        return WeaponKind.OTHER;
    }

    /**
     * 在快捷栏里挑一把锤子。
     *
     * <p>下落中（能打出重锤暴击）优先风爆，其次破甲；未下落时优先破甲，其次密度。
     * 都没有附魔时退回最左边的一把。</p>
     */
    public static int findMaceSlot(PlayerEntity player, PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        boolean falling = isFalling(player);
        int bestSlot = -1;
        int bestScore = -1;

        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !stack.isOf(Items.MACE)) {
                continue;
            }
            int score;
            if (falling) {
                score = level(stack, Enchantments.WIND_BURST) * 10 + level(stack, Enchantments.BREACH);
            } else {
                score = level(stack, Enchantments.BREACH) * 10 + level(stack, Enchantments.DENSITY);
            }
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    /** 是否处于“主动下落”状态——重锤只有在下落时才能打出暴击。 */
    public static boolean isFalling(PlayerEntity player) {
        if (player == null) {
            return false;
        }
        double threshold = OneSwapConfig.get().fallThreshold;
        if (threshold <= 0) {
            threshold = 1.5;
        }
        return !player.isOnGround()
                && player.getVelocity().y < 0
                && player.fallDistance >= threshold;
    }

    /** 读取某一附魔的等级，找不到返回 0。 */
    public static int level(ItemStack stack, net.minecraft.registry.RegistryKey<Enchantment> key) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        for (Map.Entry<RegistryEntry<Enchantment>, Integer> entry : stack.getEnchantments().getEnchantmentEntries()) {
            if (entry.getKey().matchesKey(key)) {
                return entry.getValue();
            }
        }
        return 0;
    }
}
