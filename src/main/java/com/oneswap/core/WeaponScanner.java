package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.AttributeModifiersComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributes;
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

    /**
     * 拿在手上与空手等价吗——既不给攻速也不给伤害。
     *
     * <p>判定不看物品类别，而是直接看它有没有 {@code attack_speed} / {@code attack_damage}
     * 这两个修饰符。这比列举「工具标签」更准：原版与模组的镐/铲/锄/剑/斧/三叉戟都会挂这两条，
     * 方块、食物、药水、木棍都不挂。</p>
     *
     * <p>木棍单独排除：它确实没有修饰符，但玩家攥着木棍多半是在建造，被抢成占位物会碍事，
     * 而且它随时可能被右键拿去搭方块。</p>
     */
    public static boolean isPlaceholder(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        if (kindOf(stack) != WeaponKind.OTHER) {
            return false;
        }
        if (stack.isOf(Items.STICK)) {
            return false;
        }
        return !hasCombatModifiers(stack);
    }

    /** 物品是否挂了攻速/伤害修饰符（工具、武器都有，方块与食物没有）。 */
    private static boolean hasCombatModifiers(ItemStack stack) {
        AttributeModifiersComponent modifiers = stack.get(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if (modifiers == null || modifiers.modifiers().isEmpty()) {
            return false;
        }
        EntityAttribute attackSpeed = EntityAttributes.ATTACK_SPEED.value();
        EntityAttribute attackDamage = EntityAttributes.ATTACK_DAMAGE.value();
        for (AttributeModifiersComponent.Entry entry : modifiers.modifiers()) {
            EntityAttribute attribute = entry.attribute().value();
            if (attribute == attackSpeed || attribute == attackDamage) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在快捷栏里找一格可以「暂时腾空主手」的槽位：空槽优先，其次中性物品。
     *
     * <p>中性物品见 {@link #isPlaceholder}：不带攻速/伤害修饰符的东西，{@code ATTACK_SPEED}
     * 与空手一样是基础值 4.0、{@code ATTACK_DAMAGE} 一样是 1.0，拿来当占位物与空手等价。
     * 工具（镐/铲/锄等）自带攻速修饰符，会被排除——否则手持斧按右键会跳到镐上，
     * 突进就跟着镐的攻速走。</p>
     *
     * <p>两者都按「离原武器格最近」挑：选中框只跳一格，视觉上最不突兀。</p>
     *
     * @param exclude 要排除的格（原武器所在格）
     * @return 槽位序号；找不到返回 -1
     */
    public static int findNeutralHotbarSlot(PlayerInventory inventory, int exclude) {
        if (inventory == null) {
            return -1;
        }
        int bestAir = -1;
        int bestAirDistance = Integer.MAX_VALUE;
        int bestNeutral = -1;
        int bestNeutralDistance = Integer.MAX_VALUE;
        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            if (slot == exclude) {
                continue;
            }
            ItemStack stack = inventory.getStack(slot);
            int distance = Math.abs(slot - exclude);
            if (stack.isEmpty()) {
                if (distance < bestAirDistance) {
                    bestAirDistance = distance;
                    bestAir = slot;
                }
            } else if (isPlaceholder(stack)) {
                if (distance < bestNeutralDistance) {
                    bestNeutralDistance = distance;
                    bestNeutral = slot;
                }
            }
        }
        return bestAir >= 0 ? bestAir : bestNeutral;
    }

    /**
     * 在主背包里找一个中性物品，返回 {@link PlayerInventory} 索引，找不到返回 -1。
     *
     * <p>快捷栏塞满时用它：与背包里的中性物品交换，手上自然变成占位物，武器暂存进背包，
     * 松开右键再换回来。判定与 {@link #findNeutralHotbarSlot} 完全一致。</p>
     */
    public static int findNeutralInventorySlot(PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        for (int slot = HOTBAR_SIZE; slot < PlayerInventory.MAIN_SIZE; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!stack.isEmpty() && isPlaceholder(stack)) {
                return slot;
            }
        }
        return -1;
    }

    /** 在主背包（不含快捷栏）里找一格空格，返回 {@link PlayerInventory} 索引，找不到返回 -1。 */
    public static int findEmptyInventorySlot(PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        for (int slot = HOTBAR_SIZE; slot < PlayerInventory.MAIN_SIZE; slot++) {
            if (inventory.getStack(slot).isEmpty()) {
                return slot;
            }
        }
        return -1;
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
