package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.MaceItem;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 血量与攻击恢复只读客户端本刻状态。预计伤害与保守致死下界分别记录。 */
public record CombatVitals(float health, float maximum, float absorption, float loss,
                           float cooldown, boolean lethal, int flashUntil) {
    static CombatVitals of(float hp, float max, float absorption, float estimate, float lower, float cooldown,
                           boolean reliable, int tick, CombatVitals prior) {
        if (!(hp > 0 && hp <= max && absorption >= 0) || !Float.isFinite(hp + max + absorption)) return null;
        float total = hp + absorption;
        if (!Float.isFinite(estimate)) estimate = 0;
        boolean lethal = reliable && Float.isFinite(lower) && lower >= total && estimate >= lower;
        int until = !lethal ? 0 : prior != null && prior.lethal ? prior.flashUntil : tick + 5;
        return new CombatVitals(hp, max, absorption, Math.clamp(estimate, 0, total),
                Math.clamp(cooldown, 0, 1), lethal, until);
    }

    static float maceDamage(ItemStack mace, MaceEvaluator.Target target, float attack, float cooldown, double smashFall) {
        if (attack <= 0) return 0;
        float base = attack * (0.2f + 0.8f * cooldown * cooldown);
        return MaceEvaluator.expectedDamage(mace, base, smashFall, target) * target.reduction();
    }

    static Map<UUID, CombatVitals> sample(MinecraftClient mc, OneSwapConfig cfg, List<TargetScan.Candidate> targets,
                                          AimAssist.Focus assist, AimGuide.Snapshot prompt, RangedShot shot,
                                          ProjectilePath.Trace trace, CombatScene previous) {
        if (!cfg.targetHealth && !cfg.attackCooldown) return Map.of();
        var player = mc.player;
        var hit = trace.hit();
        var result = new HashMap<UUID, CombatVitals>();
        float cooldown = player.getAttackCooldownProgress(0.5f);
        boolean attacking = WeaponScanner.kindOf(player.getMainHandStack()).isSwordOrAxe()
                || player.getMainHandStack().isOf(Items.MACE);
        for (var candidate : targets) {
            if (!candidate.visible()) continue;
            var e = candidate.entity();
            var id = candidate.id();
            boolean assisted = assist != null && assist.matches(e.getId(), id);
            boolean melee = attacking && !player.isUsingItem() && (assist != null ? assisted : candidate.actual());
            boolean main = prompt != null && prompt.shot() != null && prompt.shot().target().equals(id);
            boolean bar = cfg.targetHealth && (melee || assisted || main || e.hurtTime > 0);
            float recovery = cfg.attackCooldown && melee ? cooldown : 1;
            if (!bar) {
                if (recovery < 1) result.put(id, new CombatVitals(0, 0, 0, 0, recovery, false, 0));
                continue;
            }
            float expected = 0, lower = 0;
            boolean possible = !e.isBlocking() && !e.isInvulnerable() && candidate.enemy()
                    && e.hurtTime == 0 && !e.isDead();
            if (possible && shot != null && hit != null && id.equals(hit.entity())) {
                var target = MaceEvaluator.Target.of(e, MaceEvaluator.Damage.PROJECTILE);
                float reduction = target.reduction();
                double speed = trace.impactSpeed();
                expected = MaceEvaluator.afterArmor((float) shot.damage(speed), target, 0) * reduction;
                var motion = TargetTrack.current(e, player.age);
                if (motion != null && !motion.estimate().snap()) {
                    lower = MaceEvaluator.afterArmor(shot.minimumDamage(speed), target, 0) * reduction;
                }
            } else if (possible && melee && !player.isGliding() && player.canInteractWithEntity(e, 0)
                    && ProjectilePath.clear(mc, player.getEyePos(), e.getBoundingBox().getCenter(), e)) {
                var plan = MeleePlan.choose(player, e, cfg);
                var weapon = plan != null && plan.action() == MeleePlan.Action.MACE
                        ? player.getInventory().getStack(plan.slot()) : player.getMainHandStack();
                if (weapon.isOf(Items.MACE) && weapon.isItemEnabled(mc.world.getEnabledFeatures())
                        && !player.isBelowMinimumAttackCharge(weapon, 0)) {
                    var target = MaceEvaluator.Target.of(e, MaceEvaluator.Damage.MELEE);
                    double fall = MaceItem.shouldDealAdditionalDamage(player) ? player.fallDistance : 0;
                    expected = maceDamage(weapon, target, (float) player.getAttributeValue(EntityAttributes.ATTACK_DAMAGE),
                            cooldown, fall);
                    if (cooldown >= 1 && player.getMainHandStack().isOf(Items.MACE)) lower = expected;
                }
            }
            var prior = previous == null ? null : previous.vitals().get(id);
            var data = of(e.getHealth(), e.getMaxHealth(), e.getAbsorptionAmount(), expected, lower,
                    recovery, possible && lower > 0 && knownDefense(e), player.age, prior);
            if (data != null) result.put(id, data);
        }
        return Map.copyOf(result);
    }

    private static boolean knownDefense(LivingEntity e) {
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            var stack = e.getEquippedStack(slot);
            if (stack.isOf(Items.TOTEM_OF_UNDYING) || stack.hasEnchantments()
                    && slot != EquipmentSlot.MAINHAND && slot != EquipmentSlot.OFFHAND) return false;
        }
        return true;
    }
}
