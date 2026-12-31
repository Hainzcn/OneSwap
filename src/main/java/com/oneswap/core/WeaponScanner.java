package com.oneswap.core;

import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.AttributeModifiersComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.tag.ItemTags;

import java.util.function.Predicate;

/**
 * 物品识别与背包内查找。
 *
 * <p>识别统一走物品标签（{@link ItemTags#SWORDS} / {@link ItemTags#AXES}）加
 * {@link Items#MACE} 直判，不受模组武器的额外属性干扰。重锤候选的评分不在这里，
 * 见 {@link MaceEvaluator}。</p>
 */
public final class WeaponScanner {
    private WeaponScanner() {
    }

    public static WeaponKind kindOf(ItemStack stack) {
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

    /** 快捷栏优先。同一范围内突进等级相同时取靠前的槽位。 */
    static int findSpear(PlayerInventory inventory, boolean allowStorage) {
        int hotbar = bestSpear(inventory, 0, PlayerInventory.HOTBAR_SIZE);
        return hotbar >= 0 || !allowStorage
                ? hotbar
                : bestSpear(inventory, PlayerInventory.HOTBAR_SIZE, PlayerInventory.MAIN_SIZE);
    }

    private static int bestSpear(PlayerInventory inventory, int from, int to) {
        int bestSlot = -1;
        int bestLevel = -1;
        for (int slot = from; slot < to; slot++) {
            if (OffhandCoordinator.reserved(slot)) continue;
            ItemStack stack = inventory.getStack(slot);
            if (stack.isIn(ItemTags.SPEARS)) {
                int lungeLevel = level(stack, Enchantments.LUNGE);
                if (lungeLevel > bestLevel) {
                    bestLevel = lungeLevel;
                    bestSlot = slot;
                }
            }
        }
        return bestSlot;
    }

    static int findEmptyHotbarSlot(PlayerInventory inventory, int selected) {
        return nearestPrepSlot(inventory, selected, false);
    }

    /** 快捷栏里离选中格最近的斧；破盾用，不做背包换位。没有返回 -1。 */
    static int findAxe(PlayerInventory inventory, int selected) {
        return nearest(inventory, selected, stack -> stack.isIn(ItemTags.AXES));
    }

    /** 快捷栏里离选中格最近的重锤；破盾后的补锤用。没有返回 -1。 */
    static int findMace(PlayerInventory inventory, int selected) {
        return nearest(inventory, selected, stack -> stack.isOf(Items.MACE));
    }

    static int findNeutralHotbarSlot(PlayerInventory inventory, int selected) {
        return nearestPrepSlot(inventory, selected, true);
    }

    /** 空格优先，其次才是中性物品；各组取离选中格最近的一格。 */
    private static int nearestPrepSlot(PlayerInventory inventory, int selected, boolean allowNeutral) {
        int empty = nearest(inventory, selected, ItemStack::isEmpty);
        if (empty >= 0 || !allowNeutral) {
            return empty;
        }
        return nearest(inventory, selected, WeaponScanner::isPlaceholder);
    }

    private static int nearest(PlayerInventory inventory, int selected, Predicate<ItemStack> wanted) {
        int best = -1;
        for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
            if (slot == selected || OffhandCoordinator.reserved(slot) || !wanted.test(inventory.getStack(slot))) {
                continue;
            }
            if (best < 0 || Math.abs(slot - selected) < Math.abs(best - selected)) {
                best = slot;
            }
        }
        return best;
    }

    /** 主背包中优先借空格，满包时才用中性物品与主手交换。 */
    static int findSpearPrepStorageSlot(PlayerInventory inventory) {
        int neutral = -1;
        for (int slot = PlayerInventory.HOTBAR_SIZE; slot < PlayerInventory.MAIN_SIZE; slot++) {
            if (OffhandCoordinator.reserved(slot)) continue;
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty()) {
                return slot;
            }
            if (neutral < 0 && isPlaceholder(stack)) {
                neutral = slot;
            }
        }
        return neutral;
    }

    /**
     * 拿在手上与空手等价吗——既不给攻速也不给伤害。
     *
     * <p>判定不看物品类别，而是看它有没有 {@code attack_speed} / {@code attack_damage} 修饰符：
     * 工具与武器都挂这两条，方块、食物、药水都不挂。木棍单独排除——它确实没修饰符，
     * 但玩家攥着木棍多半是在建造，而且随时可能被右键拿去搭方块。</p>
     */
    private static boolean isPlaceholder(ItemStack stack) {
        if (stack.isEmpty() || kindOf(stack) != WeaponKind.OTHER || stack.isOf(Items.STICK)) {
            return false;
        }
        return !hasCombatModifiers(stack);
    }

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

    /** 读取某一附魔的等级，找不到返回 0。附魔是数据驱动的，只能按 key 在这件物品的附魔表里对。 */
    public static int level(ItemStack stack, RegistryKey<Enchantment> key) {
        for (var entry : stack.getEnchantments().getEnchantmentEntries()) {
            if (entry.getKey().matchesKey(key)) {
                return entry.getIntValue();
            }
        }
        return 0;
    }
}
