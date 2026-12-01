package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.AttributeModifiersComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.math.MathHelper;

import java.util.Map;

/**
 * 武器识别与快捷栏搜索。
 *
 * <p>识别统一走物品标签（{@link ItemTags#SWORDS} / {@link ItemTags#AXES}）加 {@link Items#MACE} 直判，
 * 这样不会被模组武器的额外属性干扰，也不需要解析 AttributeModifier。</p>
 */
public final class WeaponScanner {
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

    private record RankedMace(int slot, int tier, float damage) {
        boolean outranks(RankedMace other) {
            return other == null || tier > other.tier || (tier == other.tier && damage > other.damage);
        }
    }

    static int findMaceForSwap(PlayerEntity player, PlayerInventory inventory, OneSwapConfig cfg, Entity target) {
        MaceState state = maceState(player, cfg);
        if (state == MaceState.GLIDING || (cfg.onlySwapWhenFalling && !isSmashState(state))) {
            return -1;
        }
        double fall = player.fallDistance;
        float base = baseAttackDamage(player);
        MaceTarget targetInfo = MaceTarget.of(target);
        boolean crowded = isSmashState(state) && ThreatTracker.isCrowded(player, cfg);
        RankedMace hotbar = bestMace(inventory, 0, PlayerInventory.HOTBAR_SIZE, state, fall, base, targetInfo, crowded);
        if (!cfg.inventoryMaceSwap || (cfg.preferHotbarMace && hotbar != null
                && (!crowded || hotbar.tier() == TIER_CROWD))) {
            return hotbar == null ? -1 : hotbar.slot();
        }
        RankedMace storage = bestMace(inventory, PlayerInventory.HOTBAR_SIZE, PlayerInventory.MAIN_SIZE,
                state, fall, base, targetInfo, crowded);
        if (storage != null && (hotbar == null
                || (cfg.preferHotbarMace ? crowded && storage.tier() == TIER_CROWD : storage.outranks(hotbar)))) {
            return storage.slot();
        }
        return hotbar == null ? -1 : hotbar.slot();
    }

    private static RankedMace bestMace(PlayerInventory inventory, int from, int to, MaceState state, double fall,
                                       float base, MaceTarget target, boolean crowded) {
        RankedMace best = null;
        for (int slot = from; slot < to; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!stack.isOf(Items.MACE)) {
                continue;
            }
            float damage = expectedDamage(stack, state, fall, base, target);
            RankedMace candidate = new RankedMace(slot, maceTier(stack, state, target, damage, crowded), damage);
            if (candidate.outranks(best)) {
                best = candidate;
            }
        }
        return best;
    }

    /** 快捷栏优先。同一范围内突进等级相同时取靠前的槽位。 */
    static int findSpear(PlayerInventory inventory, boolean allowStorage) {
        int hotbar = bestSpear(inventory, 0, PlayerInventory.HOTBAR_SIZE);
        return hotbar >= 0 || !allowStorage ? hotbar : bestSpear(inventory, PlayerInventory.HOTBAR_SIZE, PlayerInventory.MAIN_SIZE);
    }

    private static int bestSpear(PlayerInventory inventory, int from, int to) {
        int bestSlot = -1;
        int bestLevel = -1;
        for (int slot = from; slot < to; slot++) {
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

    private enum MaceState {
        GROUND,
        FALLING,
        HIGH_FALL,
        GLIDING
    }

    /**
     * 判断玩家当前处于哪一档重锤状态。
     *
     * <p>状态只读原版字段，不额外记任何东西：{@code Entity#fallDistance}（1.21.5 起是 double）
     * 由原版在移动时维护，落地/骑乘/传送时归零，客户端这一份就是本地预测值——
     * 秒切要在发攻击包之前做决定，读它就够了。</p>
     */
    private static MaceState maceState(PlayerEntity player, OneSwapConfig cfg) {
        // 滑翔中跌距照样在涨，但原版砸击要求玩家不是滑翔状态
        if (player.isGliding()) {
            return MaceState.GLIDING;
        }
        if (player.isOnGround() || player.hasVehicle() || player.isTouchingWater()) {
            return MaceState.GROUND;
        }
        double fall = player.fallDistance;
        // 原版是严格大于：MaceItem#shouldDealAdditionalDamage 写的是 fallDistance > 1.5。
        // 恰好等于阈值那一瞬间切过去，落下去是打不出砸击的。
        if (fall <= cfg.effectiveFallThreshold()) {
            return MaceState.GROUND;
        }
        return fall >= cfg.effectiveHighFallThreshold() ? MaceState.HIGH_FALL : MaceState.FALLING;
    }

    private static final int TIER_PLAIN = 0;
    private static final int TIER_CHAIN = 1;
    private static final int TIER_KILL = 2;
    private static final int TIER_CROWD = 3;

    /** 怪群存活优先，其次选择可击杀目标，再考虑风爆连击，最后按伤害排序。 */
    private static int maceTier(ItemStack stack, MaceState state, MaceTarget target, float damage, boolean crowded) {
        boolean hasWind = level(stack, Enchantments.WIND_BURST) > 0;
        if (crowded && isSmashState(state) && hasWind) {
            return TIER_CROWD;
        }
        if (target.lethal(damage)) {
            return TIER_KILL;
        }
        if (state == MaceState.FALLING && hasWind) {
            return TIER_CHAIN;
        }
        return TIER_PLAIN;
    }

    /** 能砸出重锤暴击的两档下落（地面砸不出、滑翔砸不出，见 {@link #maceState}）。 */
    private static boolean isSmashState(MaceState state) {
        return state == MaceState.FALLING || state == MaceState.HIGH_FALL;
    }

    /** 按原版重锤加成、密度、护甲与破甲规则估算实际伤害。 */
    private static float expectedDamage(ItemStack stack, MaceState state, double fall,
                                        float base, MaceTarget target) {
        boolean smash = isSmashState(state);
        float raw = base;
        if (smash) {
            raw += smashBonus(fall) + 0.5F * level(stack, Enchantments.DENSITY) * (float) fall;
        }
        float armor = target.armor();
        if (armor <= 0.0F) {
            return raw;
        }
        float toughness = target.toughness();
        float reduction = MathHelper.clamp(armor - raw / (2.0F + toughness / 4.0F), armor * 0.2F, 20.0F);
        float effectiveness = reduction / 25.0F - 0.15F * level(stack, Enchantments.BREACH);
        return raw * (1.0F - MathHelper.clamp(effectiveness, 0.0F, 1.0F));
    }

    /** 原版砸击基础加成：分段线性，拐点在 3 格与 8 格。 */
    private static float smashBonus(double fall) {
        if (fall <= 3.0) {
            return (float) (4.0 * fall);
        }
        if (fall <= 8.0) {
            return (float) (12.0 + 2.0 * (fall - 3.0));
        }
        return (float) (22.0 + (fall - 8.0));
    }

    /**
     * 秒切瞬间自身的攻击力。
     *
     * <p>取属性值而不是物品上的修饰符：攻击力受力量效果、模组武器底子等影响，全都体现在
     * {@code ATTACK_DAMAGE} 上。比较的是「几把锤之间谁更好」，而几把锤的底子完全一样
     * （本模组的路子是让锤继承剑/斧的底子，锤自身的 attack_damage 不生效），所以这个近似只影响
     * 破甲那一项的绝对值，不影响排序方向。</p>
     */
    private static float baseAttackDamage(PlayerEntity player) {
        double value = player.getAttributeValue(EntityAttributes.ATTACK_DAMAGE);
        return value > 1.0 ? (float) value : 1.0F;
    }

    /** 供伤害估算使用的目标护甲、韧性、等效生命与减伤系数。 */
    private record MaceTarget(float armor, float toughness, float health, float reduction) {
        /** 目标不是生物（或没有目标）：无护甲、不减伤、打不死。 */
        public static final MaceTarget NONE = new MaceTarget(0.0F, 0.0F, Float.POSITIVE_INFINITY, 1.0F);

        /** 会挂保护附魔的槽位。原版 {@code enchantable/armor} 覆盖到狼铠/马铠，所以带上 BODY。 */
        private static final EquipmentSlot[] ARMOR_SLOTS = {
                EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.BODY
        };

        public static MaceTarget of(Entity entity) {
            if (!(entity instanceof LivingEntity living)) {
                return NONE;
            }
            return new MaceTarget(
                    living.getArmor(),
                    (float) living.getAttributeValue(EntityAttributes.ARMOR_TOUGHNESS),
                    living.getHealth() + living.getAbsorptionAmount(),
                    reductionOf(living));
        }

        /** 合并抗性提升和保护附魔的减伤；客户端需按附魔等级计算保护。 */
        private static float reductionOf(LivingEntity living) {
            float factor = 1.0F;
            StatusEffectInstance resistance = living.getStatusEffect(StatusEffects.RESISTANCE);
            if (resistance != null) {
                int cut = (resistance.getAmplifier() + 1) * 5;
                factor *= Math.max(25 - cut, 0) / 25.0F;
            }
            if (factor <= 0.0F) {
                return 0.0F;
            }
            int points = 0;
            for (EquipmentSlot slot : ARMOR_SLOTS) {
                points += level(living.getEquippedStack(slot), Enchantments.PROTECTION);
            }
            factor *= 1.0F - MathHelper.clamp((float) points, 0.0F, 20.0F) / 25.0F;
            return Math.max(factor, 0.0F);
        }

        /**
         * 这一点伤害（已经过甲）够不够把目标打死。
         *
         * <p>伤害吸收算在 {@link #health} 里，减伤系数折进 {@link #effectiveHealth()}。</p>
         */
        public boolean lethal(float damage) {
            return damage >= effectiveHealth();
        }

        /** 等效生命：把抗性与保护折回血量，等价于「还要打多少过甲伤害才算打死」。 */
        public float effectiveHealth() {
            return reduction > 0.0F ? health / reduction : Float.POSITIVE_INFINITY;
        }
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
    private static boolean isPlaceholder(ItemStack stack) {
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

    static int findEmptyHotbarSlot(PlayerInventory inventory, int selected) {
        return nearestPrepSlot(inventory, selected, false);
    }

    static int findNeutralHotbarSlot(PlayerInventory inventory, int selected) {
        return nearestPrepSlot(inventory, selected, true);
    }

    /** 空格优先，然后才考虑中性物品。各组按离选中格的距离排序。 */
    private static int nearestPrepSlot(PlayerInventory inventory, int selected, boolean allowNeutral) {
        int empty = -1;
        int neutral = -1;
        for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
            if (slot == selected) {
                continue;
            }
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() && (empty < 0 || Math.abs(slot - selected) < Math.abs(empty - selected))) {
                empty = slot;
            } else if (allowNeutral && empty < 0 && isPlaceholder(stack)
                    && (neutral < 0 || Math.abs(slot - selected) < Math.abs(neutral - selected))) {
                neutral = slot;
            }
        }
        return empty >= 0 ? empty : neutral;
    }

    /** 主背包中优先借空格，满包时才用中性物品与主手交换。 */
    static int findSpearPrepStorageSlot(PlayerInventory inventory) {
        int neutral = -1;
        for (int slot = PlayerInventory.HOTBAR_SIZE; slot < PlayerInventory.MAIN_SIZE; slot++) {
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
