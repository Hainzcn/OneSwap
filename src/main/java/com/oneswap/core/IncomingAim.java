package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 仅供显示的出手假设。主键是射手，既不占用真实弹体身份，也不携带防御依据。 */
public record IncomingAim(int id, UUID uuid, RangedShot.Held held, Vec3d direction,
                          List<Vec3d> path, boolean intersects) {
    record Release(UUID shooter, ProjectileForecast.Kind kind) {
        static Release of(UUID shooter, RangedShot.Held held) {
            return new Release(shooter, IncomingAim.kind(held));
        }
    }

    record Draw(PlayerEntity shooter, RangedShot.Held held, Vec3d direction, ArrowBallistics arrow) {
        ProjectileForecast.Launch launch() {
            var kind = kind(held);
            var type = kind == ProjectileForecast.Kind.TRIDENT ? EntityType.TRIDENT : EntityType.ARROW;
            return new ProjectileForecast.Launch(shooter.getId(), shooter.getUuid(), kind, ProjectileForecast.Source.UNKNOWN,
                    arrow.origin(), arrow.initialVelocity(direction), 0, ProjectileForecast.owners(shooter), false,
                    type.getDimensions().getBoxAt(arrow.origin()));
        }
    }

    static ProjectileForecast.Kind kind(RangedShot.Held held) {
        return held.weapon() == RangedShot.Weapon.TRIDENT ? ProjectileForecast.Kind.TRIDENT : ProjectileForecast.Kind.ARROW;
    }

    static List<Draw> collect(MinecraftClient mc) {
        var draws = new ArrayList<Draw>();
        var eye = mc.player.getEyePos();
        for (var other : mc.world.getPlayers()) {
            if (other == mc.player || mc.player.isTeammate(other)) continue;
            var held = RangedShot.held(other);
            if (held == null || !TargetScan.renderable(mc, other)
                    || !MarkerPolicy.allowed(mc, other, false)) continue;
            var arrow = held.shot(other).projectile();
            if (arrow.speed() <= 0 || !Targeting.open(mc, eye, arrow.origin())) continue;
            var direction = Vec3d.fromPolar(other.getPitch(), other.getHeadYaw());
            draws.add(new Draw(other, held, direction, arrow));
        }
        return draws;
    }

    static List<Draw> select(MinecraftClient mc, List<Draw> draws, Set<Release> released, int limit) {
        if (!released.isEmpty()) draws.removeIf(d -> released.contains(Release.of(d.shooter.getUuid(), d.held)));
        if (draws.size() <= limit) return draws;
        var eye = mc.player.getEyePos();
        draws.sort(Comparator.comparing((Draw d) -> !ProjectileForecast.approaching(d.arrow.origin().subtract(eye),
                        d.arrow.initialVelocity(d.direction), mc.player.getVelocity()))
                .thenComparingDouble(d -> d.arrow.origin().squaredDistanceTo(eye))
                .thenComparingInt(d -> d.shooter.getId()));
        return draws.subList(0, limit);
    }

    static IncomingAim from(RangedShot.Held held, Vec3d direction, ProjectileForecast.Prediction preview) {
        if (preview.path().size() < 2) return null;
        return new IncomingAim(preview.id(), preview.uuid(), held, direction, preview.path(),
                preview.risk() == ProjectileForecast.Risk.DIRECT);
    }

    public boolean matches(MinecraftClient mc) {
        if (!(mc.world.getEntityById(id) instanceof PlayerEntity player) || !uuid.equals(player.getUuid())
                || !TargetScan.renderable(mc, player) || mc.player.isTeammate(player)) return false;
        var now = RangedShot.held(player);
        return now != null && now.continues(held);
    }

    public boolean continues(IncomingAim old) {
        return old != null && old.id == id && old.uuid.equals(uuid) && held.continues(old.held)
                && old.intersects == intersects && old.direction.dotProduct(direction) > 0.98
                && old.path.getFirst().squaredDistanceTo(path.getFirst()) < 4;
    }
}
