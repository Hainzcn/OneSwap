package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityStatuses;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageType;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.entity.mob.GuardianEntity;
import net.minecraft.entity.mob.HoglinEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.RavagerEntity;
import net.minecraft.entity.mob.WardenEntity;
import net.minecraft.entity.mob.ZoglinEntity;
import net.minecraft.entity.passive.IronGolemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.network.packet.s2c.play.EntityDamageS2CPacket;
import net.minecraft.network.packet.s2c.play.ExplosionS2CPacket;
import net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.tag.DamageTypeTags;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 1.21.11 完全格挡可只广播格挡音效。挥臂和音效可能跨刻到达，按位置与时间双向配对。 */
public final class AttackSignals {
    private static final int WINDOW = 2;
    private static final Set<Identifier> ATTACK_SOUNDS = Set.of(
            SoundEvents.ENTITY_PLAYER_ATTACK_NODAMAGE.id(), SoundEvents.ENTITY_PLAYER_ATTACK_CRIT.id(),
            SoundEvents.ENTITY_PLAYER_ATTACK_STRONG.id(), SoundEvents.ENTITY_PLAYER_ATTACK_WEAK.id(),
            SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP.id(), SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK.id());
    private static final Map<UUID, Swing> swings = new HashMap<>();
    private static final List<Sound> sounds = new ArrayList<>();
    private static int blocking = -100;

    record Swing(UUID uuid, int id, Vec3d feet, int tick, boolean player) {}
    record Sound(Vec3d point, int tick, boolean shield) {
        boolean matches(Swing swing) {
            return Math.abs(swing.tick - tick) <= WINDOW
                    && (shield || swing.player && swing.feet.squaredDistanceTo(point) <= 0.64);
        }
    }

    private AttackSignals() {}

    static void forget(UUID uuid) {
        swings.remove(uuid);
    }

    static void clear() {
        swings.clear();
        sounds.clear();
        blocking = -100;
    }

    public static void damage(MinecraftClient mc, EntityDamageS2CPacket packet) {
        if (mc.world == null || mc.player == null) return;
        Entity source = packet.sourceCauseId() < 0 ? null : mc.world.getEntityById(packet.sourceCauseId());
        if (source == null && packet.sourceDirectId() >= 0) source = mc.world.getEntityById(packet.sourceDirectId());
        if (source instanceof ProjectileEntity shot) source = shot.getOwner();
        DamageLedger.damage(mc, packet.entityId(), source);
        if (packet.entityId() != mc.player.getId() || !ThreatAwareness.active(mc)) return;
        var direct = packet.sourceDirectId() < 0 ? null : mc.world.getEntityById(packet.sourceDirectId());
        boolean projectile = direct instanceof ProjectileEntity shot
                && ThreatAwareness.INSTANCE.contact(shot.getId(), shot.getUuid(), mc.player.age);
        boolean missing = direct == null && source != null && packet.sourceDirectId() >= 0
                && ThreatAwareness.INSTANCE.recentlyRemoved(packet.sourceDirectId(), source, mc.player.age);
        if (!(source instanceof LivingEntity) || !Targeting.opponent(mc.player, source)) return;
        boolean blast = source instanceof CreeperEntity && packet.sourceType().isIn(DamageTypeTags.IS_EXPLOSION);
        boolean beam = source instanceof GuardianEntity && packet.sourceType().getKey().filter(AttackSignals::beamDamage).isPresent()
                && ThreatAwareness.INSTANCE.recentAim(source.getUuid(), source.getId(), mc.player.age);
        if (blast || beam) {
            ThreatAwareness.INSTANCE.discharge(source.getUuid(), source.getId(), source.getEntityPos(), mc.player.age);
        }
        if (projectile || missing || blast || beam) ThreatAwareness.ranged(mc, source);
        else ThreatAwareness.attack(mc, source);
    }

    // 守卫者光束依次造成间接魔法伤害与普通生物攻击伤害，尖刺反伤也可来自同一个体。
    static boolean beamDamage(RegistryKey<DamageType> type) {
        return DamageTypes.INDIRECT_MAGIC.equals(type) || DamageTypes.MOB_ATTACK.equals(type);
    }

    public static void explosion(MinecraftClient mc, ExplosionS2CPacket packet) {
        if (ThreatAwareness.active(mc)) ThreatAwareness.explosion(mc, packet.center(), packet.radius());
    }

    public static void status(MinecraftClient mc, Entity entity, byte status) {
        if (status == EntityStatuses.PLAY_ATTACK_SOUND && (entity instanceof IronGolemEntity
                || entity instanceof RavagerEntity || entity instanceof HoglinEntity
                || entity instanceof ZoglinEntity || entity instanceof WardenEntity)) {
            melee(mc, entity, true);
        } else if (status == EntityStatuses.KINETIC_ATTACK) {
            melee(mc, entity, true);
        }
    }

    public static void melee(MinecraftClient mc, Entity entity, boolean confirmed) {
        if (!ThreatAwareness.active(mc) || !(entity instanceof LivingEntity actor)
                || !Targeting.opponent(mc.player, actor)) return;
        if (actor instanceof PlayerEntity player) {
            var range = player.getAttackRange();
            if (!range.isWithinRange(player, mc.player.getBoundingBox(), 0)
                    || !ThreatAwareness.sight(mc, actor, range.getEffectiveMaxRange(player) + range.hitboxMargin(),
                    range.hitboxMargin())) return;
        } else if (actor instanceof MobEntity mob) {
            if (!mob.isInAttackRange(mc.player) || !ThreatAwareness.sight(mc, mob, 8, 0.2)) return;
            confirmed |= mob.isAttacking() && !mob.isUsingItem();
        } else {
            return;
        }
        if (confirmed) {
            ThreatAwareness.attack(mc, actor);
        } else if (!actor.isUsingItem()) {
            swings.put(actor.getUuid(), new Swing(actor.getUuid(), actor.getId(), actor.getEntityPos(),
                    mc.player.age, actor instanceof PlayerEntity));
        }
    }

    static boolean attackSound(SoundEvent sound) {
        return ATTACK_SOUNDS.contains(sound.id());
    }

    public static void sound(MinecraftClient mc, PlaySoundS2CPacket packet) {
        var sound = packet.getSound().value();
        boolean shield = sound.id().equals(SoundEvents.ITEM_SHIELD_BLOCK.value().id());
        if ((!shield && !attackSound(sound)) || !ThreatAwareness.active(mc)) return;
        var point = new Vec3d(packet.getX(), packet.getY(), packet.getZ());
        var self = mc.player;
        if (shield && (!(self.isBlocking() || self.age - blocking <= WINDOW)
                || point.squaredDistanceTo(self.getEntityPos()) > 0.64)) return;
        if (shield && swings.isEmpty() && ThreatAwareness.INSTANCE.block(self.age)) return;
        sounds.add(new Sound(point, self.age, shield));
    }

    /** 歧义音效当刻丢弃，避免较早的候选过期后被错误归给剩下的一人。 */
    static List<Swing> paired(int tick, Map<UUID, Swing> candidates, List<Sound> events) {
        candidates.values().removeIf(s -> tick - s.tick > WINDOW);
        if (events.isEmpty()) return List.of();
        var hits = new HashSet<Swing>();
        events.removeIf(sound -> {
            if (tick - sound.tick > WINDOW) return true;
            Swing match = null;
            for (var swing : candidates.values()) {
                if (!sound.matches(swing)) continue;
                if (match != null) return true;
                match = swing;
            }
            if (match == null) return false;
            hits.add(match);
            return true;
        });
        for (var hit : hits) candidates.remove(hit.uuid);
        return List.copyOf(hits);
    }

    static void resolve(MinecraftClient mc) {
        int tick = mc.player.age;
        if (mc.player.isBlocking()) blocking = tick;
        for (var swing : paired(tick, swings, sounds)) {
            var entity = mc.world.getEntityById(swing.id);
            if (entity instanceof LivingEntity && swing.uuid.equals(entity.getUuid())) {
                ThreatAwareness.attack(mc, entity);
            }
        }
    }
}
