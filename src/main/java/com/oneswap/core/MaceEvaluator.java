package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.MaceItem;
import net.minecraft.util.math.MathHelper;

/**
 * 重锤候选的评分与选择。
 *
 * <p>评分口径是「这一锤砸下去大概掉多少血」：下落加成、密度、护甲、韧性、破甲、抗性提升与
 * 保护附魔都折算进去。只比较同一时刻的同批候选，不追求与服务端结算完全一致。</p>
 */
final class MaceEvaluator {
    private static final int TIER_PLAIN = 0;
    private static final int TIER_CHAIN = 1;
    private static final int TIER_KILL = 2;
    private static final int TIER_CROWD = 3;

    private MaceEvaluator() {
    }

    enum State {
        GROUND,
        FALLING,
        HIGH_FALL,
        GLIDING;

        /** 能砸出重锤暴击的两档下落：地面与滑翔都不算。 */
        boolean smash() {
            return this == FALLING || this == HIGH_FALL;
        }
    }

    /** 一次评分共用的上下文，避免每个候选重算状态与目标属性。 */
    record Context(State state, double fall, float base, Target target, boolean crowded) {
    }

    record Candidate(int slot, int tier, float damage) {
        boolean outranks(Candidate other) {
            return other == null || tier > other.tier || (tier == other.tier && damage > other.damage);
        }
    }

    /** 选出与背包里某格重锤交换的槽位（物品栏索引），没有可用候选返回 -1。 */
    static int findSlot(PlayerEntity player, PlayerInventory inventory, OneSwapConfig cfg, Entity target) {
        Context ctx = context(player, cfg, target);
        if (ctx == null) {
            return -1;
        }
        Candidate hotbar = best(inventory, 0, PlayerInventory.HOTBAR_SIZE, ctx);
        if (!cfg.inventoryMaceSwap || (cfg.preferHotbarMace && hotbar != null
                && (!ctx.crowded() || hotbar.tier() == TIER_CROWD))) {
            return hotbar == null ? -1 : hotbar.slot();
        }
        Candidate storage = best(inventory, PlayerInventory.HOTBAR_SIZE, PlayerInventory.MAIN_SIZE, ctx);
        if (storage != null && (hotbar == null
                || (cfg.preferHotbarMace ? ctx.crowded() && storage.tier() == TIER_CROWD
                : storage.outranks(hotbar)))) {
            return storage.slot();
        }
        return hotbar == null ? -1 : hotbar.slot();
    }

    /** 当前这一下值不值得换锤；不值得时返回 null。 */
    private static Context context(PlayerEntity player, OneSwapConfig cfg, Entity target) {
        State state = stateOf(player, cfg);
        if (state == State.GLIDING || (cfg.onlySwapWhenFalling && !state.smash())) {
            return null;
        }
        return new Context(state, player.fallDistance, baseAttackDamage(player), Target.of(target, Damage.MELEE),
                state.smash() && ThreatTracker.isCrowded(player, cfg));
    }

    /** 这一下能不能砸出 smash。破盾后的补锤与换锤共用同一份状态判断。 */
    static boolean canSmash(PlayerEntity player, OneSwapConfig cfg) {
        return stateOf(player, cfg).smash();
    }

    /**
     * 判断玩家处于哪一档重锤状态。
     *
     * <p>只读原版字段：{@code fallDistance} 由原版在移动时维护，落地、骑乘、传送时归零，
     * 客户端这一份就是本地预测值，足够在发攻击包之前做决定。</p>
     */
    static State stateOf(PlayerEntity player, OneSwapConfig cfg) {
        // 滑翔中跌距照样在涨，但原版砸击要求玩家不是滑翔状态
        if (player.isGliding()) {
            return State.GLIDING;
        }
        if (player.isOnGround() || player.hasVehicle() || player.isTouchingWater()) {
            return State.GROUND;
        }
        // 原版是严格大于：MaceItem#shouldDealAdditionalDamage 写的是 fallDistance > 1.5
        if (!MaceItem.shouldDealAdditionalDamage(player) || player.fallDistance <= cfg.fallThreshold) {
            return State.GROUND;
        }
        return player.fallDistance >= cfg.highFallThreshold ? State.HIGH_FALL : State.FALLING;
    }

    private static Candidate best(PlayerInventory inventory, int from, int to, Context ctx) {
        Candidate best = null;
        for (int slot = from; slot < to; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (OffhandCoordinator.reserved(slot) || !stack.isOf(Items.MACE)) {
                continue;
            }
            float damage = expectedDamage(stack, ctx);
            Candidate candidate = new Candidate(slot, tier(stack, ctx, damage), damage);
            if (candidate.outranks(best)) {
                best = candidate;
            }
        }
        return best;
    }

    /** 怪群存活优先，其次选可击杀目标，再考虑风爆连击，最后按伤害排序。 */
    private static int tier(ItemStack stack, Context ctx, float damage) {
        boolean wind = WeaponScanner.level(stack, Enchantments.WIND_BURST) > 0;
        if (ctx.crowded() && wind) {
            return TIER_CROWD;
        }
        if (ctx.target().lethal(damage)) {
            return TIER_KILL;
        }
        if (ctx.state() == State.FALLING && wind) {
            return TIER_CHAIN;
        }
        return TIER_PLAIN;
    }

    /** 按原版重锤加成、密度、护甲与破甲规则估算实际伤害。 */
    static float expectedDamage(ItemStack stack, Context ctx) {
        float raw = ctx.base();
        if (ctx.state().smash()) {
            raw += smashBonus(ctx.fall())
                    + 0.5F * WeaponScanner.level(stack, Enchantments.DENSITY) * (float) ctx.fall();
        }
        return afterArmor(raw, ctx.target, WeaponScanner.level(stack, Enchantments.BREACH));
    }

    static float afterArmor(float raw, Target target, int breach) {
        float armor = target.armor;
        if (armor <= 0) return raw;
        float reduction = MathHelper.clamp(armor - raw / (2 + target.toughness / 4), armor * 0.2F, 20);
        return raw * (1 - MathHelper.clamp(reduction / 25 - 0.15F * breach, 0, 1));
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
     * <p>取属性值而不是物品修饰符：它已经把力量效果与武器底子算进来了。几把候选锤的底子相同，
     * 所以这个近似只影响破甲项的绝对值，不改变排序方向。</p>
     */
    static float baseAttackDamage(PlayerEntity player) {
        double value = player.getAttributeValue(EntityAttributes.ATTACK_DAMAGE);
        return value > 1.0 ? (float) value : 1.0F;
    }

    enum Damage { MELEE, PROJECTILE, FALL }

    /** 供伤害估算使用的目标护甲、韧性、等效生命与减伤系数。 */
    record Target(float armor, float toughness, float health, float reduction) {
        /** 目标不是生物：无护甲、不减伤、打不死。 */
        static final Target NONE = new Target(0.0F, 0.0F, Float.POSITIVE_INFINITY, 1.0F);

        /** 会挂保护附魔的槽位。原版 {@code enchantable/armor} 覆盖到狼铠/马铠，所以带上 BODY。 */
        private static final EquipmentSlot[] ARMOR_SLOTS = {
                EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.BODY
        };

        static Target of(Entity entity, Damage type) {
            if (!(entity instanceof LivingEntity living)) {
                return NONE;
            }
            return new Target(living.getArmor(),
                    (float) living.getAttributeValue(EntityAttributes.ARMOR_TOUGHNESS),
                    living.getHealth() + living.getAbsorptionAmount(),
                    reductionOf(living, type));
        }

        /** 合并抗性提升与保护附魔的减伤；保护附魔的等级客户端可读。 */
        static float reductionOf(LivingEntity living, Damage type) {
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
                var stack = living.getEquippedStack(slot);
                points += WeaponScanner.level(stack, Enchantments.PROTECTION);
                points += switch (type) {
                    case MELEE -> 0;
                    case PROJECTILE -> 2 * WeaponScanner.level(stack, Enchantments.PROJECTILE_PROTECTION);
                    case FALL -> 3 * WeaponScanner.level(stack, Enchantments.FEATHER_FALLING);
                };
            }
            factor *= 1.0F - MathHelper.clamp((float) points, 0.0F, 20.0F) / 25.0F;
            return Math.max(factor, 0.0F);
        }

        /** 这一点过甲伤害够不够把目标打死。伤害吸收已算进生命，减伤折进等效生命。 */
        boolean lethal(float damage) {
            return damage >= effectiveHealth();
        }

        private float effectiveHealth() {
            return reduction > 0.0F ? health / reduction : Float.POSITIVE_INFINITY;
        }
    }
}
