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
        if (stack.isIn(ItemTags.SPEARS)) {
            return WeaponKind.SPEAR;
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
            int score = maceScore(stack, falling);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    /**
     * 在快捷栏里挑一把长矛。
     *
     * <p>只按突进（{@link Enchantments#LUNGE}）等级打分：伤害和攻速在秒切时取的是
     * 旧武器（空手）的属性，唯一真正生效的就是长矛的突进附魔。等级相同取最左边一把。</p>
     */
    public static int findSpearSlot(PlayerEntity player, PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        int bestSlot = -1;
        int bestScore = -1;

        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !stack.isIn(ItemTags.SPEARS)) {
                continue;
            }
            int score = spearScore(stack);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    /**
     * 在主背包（不含快捷栏）里挑一把长矛，返回 {@link PlayerInventory} 索引，找不到返回 -1。
     *
     * <p>索引区间与 {@link #findMaceInInventory} 一致：0-8 是快捷栏，9..MAIN_SIZE 是主背包。
     * 打分规则也与快捷栏那把相同（突进等级优先），保证「背包路径」选出来的矛和
     * 「快捷栏路径」会选的是同一把。</p>
     */
    public static int findSpearInInventory(PlayerEntity player, PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        int bestSlot = -1;
        int bestScore = -1;

        for (int slot = HOTBAR_SIZE; slot < PlayerInventory.MAIN_SIZE; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !stack.isIn(ItemTags.SPEARS)) {
                continue;
            }
            int score = spearScore(stack);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    /** 长矛打分：只有突进附魔真正影响前刺结算，等级相同取更靠前的一把。 */
    private static int spearScore(ItemStack stack) {
        return level(stack, Enchantments.LUNGE) * 10;
    }

    /**
     * 在主背包（不含快捷栏）里挑一把锤子，返回 {@link PlayerInventory} 索引，找不到返回 -1。
     *
     * <p>索引区间是 9..{@link PlayerInventory#MAIN_SIZE}：0-8 是快捷栏，9 之后才是主背包。</p>
     */
    public static int findMaceInInventory(PlayerEntity player, PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        boolean falling = isFalling(player);
        int bestSlot = -1;
        int bestScore = -1;

        for (int slot = HOTBAR_SIZE; slot < PlayerInventory.MAIN_SIZE; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !stack.isOf(Items.MACE)) {
                continue;
            }
            int score = maceScore(stack, falling);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    /** 锤子打分：下落时风爆权重最高，否则破甲权重最高。 */
    private static int maceScore(ItemStack stack, boolean falling) {
        if (falling) {
            return level(stack, Enchantments.WIND_BURST) * 10 + level(stack, Enchantments.BREACH);
        }
        return level(stack, Enchantments.BREACH) * 10 + level(stack, Enchantments.DENSITY);
    }

    /**
     * 是否处于可打出重锤暴击的下落状态。
     *
     * <p>判定条件对齐原版重锤的砸击要求：离地且累计跌落距离达到阈值。
     * 这里刻意不额外判断竖直速度——跳跃顶点那一瞬速度可能为 0，加了会漏判。</p>
     */
    public static boolean isFalling(PlayerEntity player) {
        if (player == null) {
            return false;
        }
        double threshold = OneSwapConfig.get().fallThreshold;
        if (threshold <= 0) {
            threshold = 1.5;
        }
        return !player.isOnGround() && player.fallDistance >= threshold;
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
