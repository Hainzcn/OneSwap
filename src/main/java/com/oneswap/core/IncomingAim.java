package com.oneswap.core;

import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.ProjectileForecast.Launch;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** 出手假设只用于标记与虚线。以射手为主键，不占用真实弹体身份。 */
public record IncomingAim(int id, UUID uuid, Kind kind, RangedShot.Held held, Vec3d direction,
                          List<Vec3d> path, boolean intersects) {
    record Draw(LivingEntity shooter, RangedShot.Held held, Launch launch) {}

    static Kind kind(RangedShot.Held held) {
        return held.weapon() == RangedShot.Weapon.TRIDENT ? Kind.TRIDENT : Kind.ARROW;
    }

    private static Launch launch(LivingEntity shooter, Kind kind, Vec3d origin, Vec3d velocity) {
        var type = switch (kind) {
            case ARROW -> EntityType.ARROW;
            case TRIDENT -> EntityType.TRIDENT;
            case SMALL_FIREBALL -> EntityType.SMALL_FIREBALL;
            case FIREBALL -> EntityType.FIREBALL;
            case POTION -> EntityType.SPLASH_POTION;
            case BREEZE -> EntityType.BREEZE_WIND_CHARGE;
            default -> throw new IllegalArgumentException(kind.name());
        };
        var body = type.getDimensions().getBoxAt(kind.wind() ? origin.add(0, -0.15F, 0) : origin);
        return new Launch(shooter.getId(), shooter.getUuid(), kind, ProjectileForecast.Source.UNKNOWN,
                origin, velocity, 0, ProjectileForecast.owners(shooter), false, body,
                kind.fireball() ? 0.1 : 0);
    }

    static boolean sample(MinecraftClient mc, LivingEntity actor) {
        if (actor instanceof MobEntity mob) {
            if (!ShotHistory.INSTANCE.sampleMob(mob.getUuid(), mob.getId(), mc.player.age)) return false;
        } else if (!(actor instanceof PlayerEntity)) return false;
        return TargetScan.eligible(mc, actor) && !mc.player.isTeammate(actor);
    }

    static List<Draw> collect(MinecraftClient mc, List<LivingEntity> actors, boolean sense) {
        var draws = new ArrayList<Draw>();
        for (var actor : actors) {
            if (actor instanceof PlayerEntity player) {
                var held = RangedShot.held(player);
                if (held == null) continue;
                var key = ShotHistory.Key.of(player, kind(held));
                if (!ShotHistory.INSTANCE.focused(key, held,
                        mc.player.age, player.getHeadYaw(), mc.player.getX() - player.getX(),
                        mc.player.getZ() - player.getZ()) || !ShotHistory.INSTANCE.ready(key, mc.player.age)) continue;
                if (sense && held.weapon() == RangedShot.Weapon.BOW) ThreatAwareness.aim(mc, player, ThreatAwareness.Charge.UNKNOWN);
                var arrow = held.shot(player).projectile();
                if (arrow.speed() <= 0) continue;
                var velocity = arrow.initialVelocity(ThreatAwareness.look(player));
                draws.add(new Draw(actor, held, launch(actor, key.kind(), arrow.origin(), velocity)));
            } else if (actor instanceof MobEntity mob) {
                var kind = MobShot.aimedAt(mc, mob, sense);
                if (kind == null) continue;
                var shot = MobShot.predict(mob, kind, mc.player);
                if (shot.velocity().lengthSquared() < 1e-8) continue;
                draws.add(new Draw(actor, null, launch(actor, kind, shot.origin(), shot.velocity())));
            }
        }
        var eye = mc.player.getEyePos();
        draws.sort(Comparator.comparing((Draw d) -> !ProjectileForecast.approaching(d.launch.origin().subtract(eye),
                        d.launch.velocity(), mc.player.getVelocity()))
                .thenComparingDouble(d -> d.launch.origin().squaredDistanceTo(eye))
                .thenComparingInt(d -> d.shooter.getId()));
        return draws;
    }

    static IncomingAim from(RangedShot.Held held, ProjectileForecast.Prediction preview) {
        if (preview.path().size() < 2 || held == null && !preview.threatensSelf()) return null;
        var direction = preview.path().get(1).subtract(preview.origin()).normalize();
        return new IncomingAim(preview.id(), preview.uuid(), preview.kind(), held, direction, preview.path(),
                preview.risk() == ProjectileForecast.Risk.DIRECT);
    }

    public boolean matches(MinecraftClient mc) {
        if (!(mc.world.getEntityById(id) instanceof LivingEntity actor) || !uuid.equals(actor.getUuid())
                || !TargetScan.eligible(mc, actor) || mc.player.isTeammate(actor)) return false;
        if (!ShotHistory.INSTANCE.ready(ShotHistory.Key.of(actor, kind), mc.player.age)) return false;
        if (actor instanceof MobEntity mob) {
            var action = MobShot.action(mob);
            return action != null && action.kind() == kind;
        }
        if (!(actor instanceof PlayerEntity player)) return false;
        var now = RangedShot.held(player);
        return now != null && now.continues(held);
    }

    public boolean continues(IncomingAim old) {
        return old != null && old.id == id && old.uuid.equals(uuid) && kind == old.kind
                && (held == null ? old.held == null : held.continues(old.held))
                && old.intersects == intersects && old.direction.dotProduct(direction) > 0.98
                && old.path.getFirst().squaredDistanceTo(path.getFirst()) < 4;
    }
}
