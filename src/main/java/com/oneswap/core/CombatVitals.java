package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.LivingEntityAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.MaceItem;
import net.minecraft.registry.tag.EntityTypeTags;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 血量、预计损失和致死标记共用本刻可执行的单次攻击。下界不包含暴击或后续伤害。 */
public record CombatVitals(float health, float maximum, float absorption, float loss, boolean lethal) {
    record Damage(float estimate, float lower) {
        static final Damage NONE = new Damage(0, 0);
    }

    static CombatVitals of(float hp, float max, float absorption, Damage damage, boolean reliable) {
        if (!(hp > 0 && hp <= max && absorption >= 0) || !Float.isFinite(hp + max + absorption)) return null;
        float total = hp + absorption;
        float estimate = Float.isFinite(damage.estimate) ? damage.estimate : 0;
        boolean lethal = reliable && damage.lower >= total && estimate >= damage.lower;
        return new CombatVitals(hp, max, absorption, Math.clamp(estimate, 0, total), lethal);
    }

    static Map<UUID, CombatVitals> sample(MinecraftClient mc, OneSwapConfig cfg, List<TargetScan.Candidate> targets,
                                          AimAssist.Focus assist, AimGuide.Snapshot prompt, RangedShot shot,
                                          ProjectilePath.Trace trace) {
        if (!cfg.targetHealth) return Map.of();
        var player = mc.player;
        var result = new HashMap<UUID, CombatVitals>();
        var hand = WeaponScanner.kindOf(player.getMainHandStack());
        boolean attacking = (hand.isSwordOrAxe() || hand == WeaponKind.MACE) && !player.isUsingItem();
        for (var candidate : targets) {
            if (!candidate.visible()) continue;
            var e = candidate.entity();
            var id = candidate.id();
            boolean assisted = assist != null && assist.matches(e.getId(), id);
            boolean melee = attacking && (candidate.actual() || assisted && assist.mode() == AimAssist.Mode.SMASH);
            boolean main = prompt != null && prompt.shot() != null && prompt.shot().target().equals(id);
            boolean ranged = shot != null && firstHit(trace, id);
            if (!melee && !ranged && !assisted && !main && e.hurtTime <= 0) continue;
            Damage damage = Damage.NONE;
            if ((ranged || melee) && candidate.enemy() && vulnerable(e)) {
                damage = ranged ? projectile(mc, e, shot, trace) : melee(mc, e, assisted);
            }
            var data = of(e.getHealth(), e.getMaxHealth(), e.getAbsorptionAmount(), damage,
                    damage.lower > 0 && knownDefense(e, ranged));
            if (data != null) result.put(id, data);
        }
        return Map.copyOf(result);
    }

    static boolean firstHit(ProjectilePath.Trace trace, UUID id) {
        var hit = trace.hit();
        return hit != null && hit.type() == ProjectilePath.Type.ENTITY && id.equals(hit.entity())
                && trace.impactSpeed() > 0 && Double.isFinite(trace.impactSpeed());
    }

    private static Damage projectile(MinecraftClient mc, LivingEntity e, RangedShot shot, ProjectilePath.Trace trace) {
        var player = mc.player;
        var held = RangedShot.held(player);
        if (held == null || held.weapon() != shot.weapon() || shot.projectile().speed() <= 0) return Damage.NONE;
        var weapon = player.getStackInHand(held.hand());
        if (!weapon.isItemEnabled(mc.world.getEnabledFeatures()) || player.getItemCooldownManager().isCoolingDown(weapon)
                || weapon.isOf(Items.TRIDENT) && weapon.willBreakNextUse()) return Damage.NONE;
        var target = MaceEvaluator.Target.of(e, MaceEvaluator.Damage.PROJECTILE);
        var motion = TargetTrack.current(e, player.age);
        boolean stable = motion != null && !motion.estimate().snap()
                && motion.estimate().spread(trace.hit().time()) <= e.getWidth() / 2;
        return projectileDamage(shot, trace.impactSpeed(), target, stable);
    }

    static Damage projectileDamage(RangedShot shot, double speed, MaceEvaluator.Target target, boolean stable) {
        float estimate = MaceEvaluator.afterArmor((float) shot.damage((float) speed), target, 0) * target.reduction();
        // 原版散度在三个轴分别加入至多 0.0172275，再乘发射速度。空气阻力不会放大该误差。
        double minimum = speed - Math.sqrt(3) * 0.0172275 * shot.projectile().speed();
        float lower = stable && minimum > 0
                ? MaceEvaluator.afterArmor(shot.minimumDamage((float) minimum), target, 0) * target.reduction() : 0;
        return new Damage(estimate, lower);
    }

    private static Damage melee(MinecraftClient mc, LivingEntity e, boolean assisted) {
        var player = mc.player;
        if (player.isGliding() || !player.canInteractWithEntity(e, 0)
                || !ProjectilePath.clear(mc, player.getEyePos(), e.getBoundingBox().getCenter(), e)) return Damage.NONE;
        var weapon = SwapController.getInstance().previewWeapon(mc, e, assisted);
        if (weapon.isEmpty() || !weapon.isItemEnabled(mc.world.getEnabledFeatures())
                || player.isBelowMinimumAttackCharge(weapon, 0)) return Damage.NONE;
        var target = MaceEvaluator.Target.of(e, MaceEvaluator.Damage.MELEE);
        double fall = weapon.isOf(Items.MACE) && MaceItem.shouldDealAdditionalDamage(player) ? player.fallDistance : 0;
        float cooldown = player.getAttackCooldownProgress(0.5f);
        float attack = (float) player.getAttributeValue(EntityAttributes.ATTACK_DAMAGE);
        return meleeDamage(weapon, target, attack, cooldown, fall, bonus(weapon, e.getType()));
    }

    private static float bonus(ItemStack weapon, EntityType<?> type) {
        int sharp = WeaponScanner.level(weapon, Enchantments.SHARPNESS);
        float bonus = sharp > 0 ? (sharp + 1) * 0.5f : 0;
        if (type.isIn(EntityTypeTags.SENSITIVE_TO_SMITE)) bonus += 2.5f * WeaponScanner.level(weapon, Enchantments.SMITE);
        if (type.isIn(EntityTypeTags.SENSITIVE_TO_BANE_OF_ARTHROPODS)) {
            bonus += 2.5f * WeaponScanner.level(weapon, Enchantments.BANE_OF_ARTHROPODS);
        }
        return bonus;
    }

    static Damage meleeDamage(ItemStack weapon, MaceEvaluator.Target target, float attack, float cooldown,
                              double smashFall, float bonus) {
        if (weapon.isEmpty() || attack <= 0) return Damage.NONE;
        float base = attack * (0.2f + cooldown * cooldown * 0.8f) + cooldown * bonus;
        float estimate = MaceEvaluator.expectedDamage(weapon, base, smashFall, target) * target.reduction();
        return new Damage(estimate, cooldown >= 1 ? estimate : 0);
    }

    private static boolean vulnerable(LivingEntity e) {
        return e.canHit() && e.isAttackable() && !e.isDead() && !(e instanceof PlayerEntity player && player.isCreative())
                && exposed(e.canTakeDamage(), e.isBlocking(), e.getActiveItem(), e.hurtTime, e.timeUntilRegen);
    }

    static boolean exposed(boolean damageable, boolean blocking, ItemStack active, int hurt, int regen) {
        return damageable && !blocking && !active.contains(DataComponentTypes.BLOCKS_ATTACKS) && hurt == 0 && regen <= 10;
    }

    private static boolean knownDefense(LivingEntity e, boolean ranged) {
        var type = e.getType();
        if (type == EntityType.ENDER_DRAGON || type == EntityType.WITHER || type == EntityType.ARMADILLO
                || type == EntityType.WARDEN || ranged && (type == EntityType.ENDERMAN || type == EntityType.SHULKER
                || type == EntityType.BREEZE)) return false;
        // 远端可能只同步药水粒子，客户端缺少效果种类或等级时不能确认抗性。
        var particles = e.getDataTracker().get(LivingEntityAccessor.oneswap$getPotionSwirls());
        if (particles.size() > e.getStatusEffects().size()) return false;
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            var stack = e.getEquippedStack(slot);
            if (!knownEquipment(stack, slot)) return false;
        }
        return true;
    }

    static boolean knownEquipment(ItemStack stack, EquipmentSlot slot) {
        if (stack.contains(DataComponentTypes.DEATH_PROTECTION) || stack.isOf(Items.WOLF_ARMOR)) return false;
        if (slot == EquipmentSlot.MAINHAND || slot == EquipmentSlot.OFFHAND) return true;
        for (var enchantment : stack.getEnchantments().getEnchantments()) {
            if (!enchantment.matchesKey(Enchantments.PROTECTION)
                    && !enchantment.matchesKey(Enchantments.PROJECTILE_PROTECTION)) return false;
        }
        return true;
    }
}
