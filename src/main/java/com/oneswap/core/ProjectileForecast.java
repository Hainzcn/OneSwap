package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.PersistentProjectileAccessor;
import com.oneswap.mixin.ProjectileAccessor;
import com.oneswap.mixin.TridentAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.BreezeWindChargeEntity;
import net.minecraft.entity.projectile.AbstractWindChargeEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.entity.projectile.TridentEntity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.item.Items;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 按本刻实际弹体重建。风险消费者共享首碰和到达时间，关闭绘制时不分配轨迹节点。 */
public final class ProjectileForecast {
    public enum Kind {
        PEARL, ARROW, TRIDENT, WIND, BREEZE;

        boolean persistent() { return this == ARROW || this == TRIDENT; }

        double blastRadius() {
            return switch (this) {
                case WIND -> 2.4;
                case BREEZE -> 6;
                default -> 0;
            };
        }
    }
    public enum Source { SELF, TEAM, HOSTILE, UNKNOWN }
    public enum Risk { NONE, DIRECT, BLAST }
    public record Prediction(int id, UUID uuid, Kind kind, Source source, Vec3d origin, Vec3d direction,
                             Vec3d impact, Vec3d teleport, double time, double speed, Risk risk,
                             List<Vec3d> path) {
        public boolean danger() { return risk != Risk.NONE; }
        boolean credible() { return danger() && time <= 10 && source == Source.HOSTILE; }
    }

    record Options(boolean pearls, boolean paths, boolean warnings, boolean guard) {
        boolean active() { return pearls || paths || warnings || guard; }
        boolean full(Kind kind) { return kind == Kind.PEARL ? pearls : paths; }
    }

    record Launch(int id, UUID uuid, Kind kind, Source source, Vec3d origin, Vec3d velocity,
                  int age, Set<UUID> owners, boolean leftOwner, Box body) {}

    interface Terrain extends ProjectilePath.Terrain {
        default boolean clear(Vec3d from, Vec3d to) { return true; }
        default boolean landing(Launch launch, Vec3d from) { return false; }
    }

    private ProjectileForecast() {}

    static Options options(OneSwapConfig cfg, boolean hud) {
        return new Options(hud && cfg.pearlLanding, hud && cfg.incomingPaths, hud && cfg.dangerWarning,
                cfg.smartActive() && (cfg.smartShield || cfg.smartTotem));
    }

    static Source source(boolean self, boolean teammate, boolean hostile) {
        if (self) return Source.SELF;
        if (teammate) return Source.TEAM;
        return hostile ? Source.HOSTILE : Source.UNKNOWN;
    }

    private static Kind type(ProjectileEntity e) {
        if (e instanceof EnderPearlEntity) return Kind.PEARL;
        if (e instanceof AbstractWindChargeEntity wind) {
            if (wind.accelerationPower != 0) return null;
            return e instanceof BreezeWindChargeEntity ? Kind.BREEZE : Kind.WIND;
        }
        if (!(e instanceof PersistentProjectileEntity arrow) || arrow.isNoClip()
                || ((PersistentProjectileAccessor) arrow).oneswap$isInGround()) return null;
        if (e instanceof TridentEntity) return ((TridentAccessor) e).oneswap$dealtDamage() ? null : Kind.TRIDENT;
        return e.getType() == EntityType.ARROW || e.getType() == EntityType.SPECTRAL_ARROW ? Kind.ARROW : null;
    }

    private static Set<UUID> owners(Entity owner) {
        if (owner == null) return Set.of();
        var root = owner.getRootVehicle();
        if (root == owner && !root.hasPassengers()) return Set.of(owner.getUuid());
        return root.streamSelfAndPassengers().filter(Entity::canBeHitByProjectile)
                .map(Entity::getUuid).collect(Collectors.toUnmodifiableSet());
    }

    static List<Prediction> observe(MinecraftClient mc, int fullPaths) {
        if (mc.player == null || mc.world == null || !mc.player.isAlive() || mc.player.isSpectator()
                || mc.isPaused() || mc.currentScreen != null) return List.of();
        var cfg = OneSwapConfig.get();
        var options = options(cfg, CombatScene.active(mc));
        if (!options.active()) return List.of();
        var player = mc.player;
        Vec3d eye = player.getEyePos();
        var launches = new ArrayList<Launch>();
        if (options.pearls && player.isHolding(Items.ENDER_PEARL) && PearlTracker.current() == null) {
            var pearl = PlayerPath.of(mc).shot(0).launch(player.getRotationVector());
            launches.add(new Launch(-1, player.getUuid(), Kind.PEARL, Source.SELF, pearl.position(),
                    pearl.velocity(), 0, owners(player), false, EntityType.ENDER_PEARL.getDimensions().getBoxAt(pearl.position())));
        }
        for (var entity : mc.world.getEntities()) {
            if (!(entity instanceof ProjectileEntity e) || e.isRemoved() || e.isTouchingWater() || e.isInLava()
                    || e.getVelocity().lengthSquared() < 1e-8 || e.squaredDistanceTo(player) > 96 * 96) continue;
            Kind kind = type(e);
            if (kind == null || (kind == Kind.PEARL ? !options.pearls : !options.paths && !options.warnings && !options.guard)) continue;
            if (kind != Kind.PEARL && !approaching(e.getEntityPos().subtract(eye), e.getVelocity(), player.getVelocity())) continue;
            Entity owner = e.getOwner();
            Source source = source(owner == player, owner != null && player.isTeammate(owner),
                    owner != null && (ThreatTracker.isThreat(owner, player, cfg.hostilePlayerTracking)
                            || owner instanceof PlayerEntity other && EnemyMarks.preferred(other)
                            || DamageLedger.INSTANCE.attackedBy(owner.getUuid())));
            if (source == Source.TEAM || source == Source.SELF && kind != Kind.PEARL) continue;
            if (source == Source.UNKNOWN && !options.full(kind) && !options.warnings) continue;
            if (source != Source.SELF && (e.isInvisibleTo(player) || !Targeting.open(mc, eye, e.getEntityPos()))) continue;
            launches.add(new Launch(e.getId(), e.getUuid(), kind, source, e.getEntityPos(), e.getVelocity(), e.age,
                    owners(owner), ((ProjectileAccessor) e).oneswap$leftOwner(), e.getBoundingBox()));
        }
        if (launches.isEmpty()) return List.of();
        var scene = ProjectilePath.bodies(mc, Set.of(), e -> true);
        var terrain = new Terrain() {
            public ProjectilePath.Hit block(Vec3d from, Vec3d to, int tick) {
                return ProjectilePath.obstruction(mc, from, to, tick);
            }

            public boolean clear(Vec3d from, Vec3d to) {
                return Targeting.open(mc, from, to);
            }

            public boolean landing(Launch launch, Vec3d from) {
                var owner = launch.id < 0 ? player : mc.world.getEntityById(launch.id) instanceof EnderPearlEntity e
                        ? e.getOwner() : null;
                return owner instanceof PlayerEntity target && target.isAlive() && mc.world.isSpaceEmpty(target,
                        target.getDimensions(EntityPose.STANDING).getBoxAt(from));
            }
        };
        var results = new ArrayList<Prediction>();
        if (options.paths && launches.size() > fullPaths) {
            launches.sort(Comparator.comparingDouble(a -> a.origin.squaredDistanceTo(eye)));
        }
        var shortPaths = new Options(false, false, true, options.guard);
        for (var launch : launches) {
            Entity projectile = launch.id < 0 ? null : mc.world.getEntityById(launch.id);
            Entity owner = projectile instanceof ProjectileEntity e ? e.getOwner() : player;
            var bodies = new ArrayList<ProjectilePath.Body>();
            for (var body : scene) {
                if (body.id().equals(launch.uuid)) continue;
                var e = mc.world.getEntity(body.id());
                if (e == null) continue;
                if (launch.kind.blastRadius() > 0 && (e.noClip || e instanceof AbstractWindChargeEntity
                        || e.getType() == EntityType.END_CRYSTAL)) continue;
                if (launch.kind.persistent() && owner instanceof PlayerEntity archer
                        && e instanceof PlayerEntity other && !archer.shouldDamagePlayer(other)) continue;
                bodies.add(body);
            }
            var detail = options.paths && launch.kind != Kind.PEARL && --fullPaths < 0 ? shortPaths : options;
            var result = solve(launch, bodies, player.getUuid(), PlayerPath.of(mc), terrain, detail);
            if (result != null) results.add(result);
        }
        results.sort(Comparator.comparing((Prediction p) -> !p.danger()).thenComparingDouble(Prediction::time)
                .thenComparing(Prediction::uuid));
        return List.copyOf(results);
    }

    static boolean approaching(Vec3d delta, Vec3d v, Vec3d player) {
        Vec3d relative = v.subtract(player);
        double time = Math.clamp(-(delta.x * relative.x + delta.z * relative.z)
                / Math.max(1e-9, relative.horizontalLengthSquared()), 0, 36);
        double margin = 6 + 0.45 * time + player.horizontalLength() * time;
        return delta.add(relative.multiply(time)).horizontalLengthSquared() <= margin * margin;
    }

    private static boolean departed(Launch launch, List<ProjectilePath.Body> bodies, UUID player, PlayerPath path,
                                    Vec3d from, Vec3d velocity, int tick) {
        if (launch.owners.isEmpty()) return true;
        Box area = launch.body.offset(from.subtract(launch.origin)).stretch(velocity).expand(1);
        if (launch.owners.contains(player) && path.at(tick).body().intersects(area)) return false;
        for (var body : bodies) {
            if (launch.owners.contains(body.id()) && body.at(tick).intersects(area)) return false;
        }
        return true;
    }

    private static Risk risk(Launch launch, ProjectilePath.Hit hit, UUID player, PlayerPath path,
                             Terrain terrain, int tick) {
        if (launch.kind == Kind.PEARL) return Risk.NONE;
        if (player.equals(hit.entity())) return Risk.DIRECT;
        double radius = launch.kind.blastRadius();
        if (radius == 0) return Risk.NONE;
        var center = hit.side() == null ? hit.position()
                : hit.position().add(Vec3d.of(hit.side().getVector()).multiply(0.25));
        var self = path.at(tick);
        var offset = path.at(tick + 1).feet().subtract(self.feet()).multiply(hit.time() - tick);
        return self.feet().add(offset).squaredDistanceTo(center) < radius * radius
                && terrain.clear(self.eye().add(offset), center) ? Risk.BLAST : Risk.NONE;
    }

    static Prediction solve(Launch launch, List<ProjectilePath.Body> bodies, UUID player, PlayerPath path,
                            Terrain terrain, Options options) {
        boolean pearl = launch.kind == Kind.PEARL;
        boolean whole = options.full(launch.kind);
        Vec3d from = launch.origin;
        Vec3d v = launch.velocity;
        boolean visible = whole;
        List<Vec3d> nodes = whole || options.warnings ? new ArrayList<>(whole ? 16 : 4) : List.of();
        if (whole) nodes.add(from);
        Vec3d[] tail = !whole && options.warnings ? new Vec3d[4] : null;
        boolean left = launch.leftOwner;
        int limit = pearl ? 80 : !whole && !options.warnings ? 10 : 36;
        for (int t = 0; t < limit; t++) {
            if (pearl) v = new PearlBallistics.Pearl(from, v, launch.age + t).next().velocity();
            Vec3d to = from.add(v);
            var block = terrain.block(from, to, t);
            // 箭与三叉戟在检测首碰前更新所有者豁免，珍珠与风弹在完成移动之后更新。
            if (!left && launch.kind.persistent()) left = departed(launch, bodies, player, path, from, v, t);
            double margin = ArrowBallistics.margin(launch.age + t + 1);
            var first = ProjectilePath.first(block, bodies, from, to, t, 1, margin, left ? Set.of() : launch.owners);
            if (left || !launch.owners.contains(player)) {
                var self = path.at(t);
                var next = path.at(t + 1);
                if (!next.reliable() && !pearl) break;
                if (next.reliable()) first = ProjectilePath.nearer(first, from, to, t, player,
                        self.body().expand(margin), next.feet().subtract(self.feet()));
            }
            if (first != null && first.type() == ProjectilePath.Type.UNKNOWN) break;
            Vec3d end = first == null ? to : first.position();
            if (visible && terrain.clear(path.at(0).eye(), end.lerp(from, 0.01))) nodes.add(end);
            else visible = false;
            if (tail != null) tail[t % 4] = from;
            if (first != null) {
                Risk risk = risk(launch, first, player, path, terrain, t);
                if (!whole && risk == Risk.NONE) return null;
                if (tail != null) {
                    for (int i = Math.max(0, t - 2); i <= t; i++) {
                        Vec3d node = tail[i % 4];
                        if (terrain.clear(path.at(0).eye(), node)) nodes.add(node);
                        else nodes.clear();
                    }
                    if (terrain.clear(path.at(0).eye(), end.lerp(from, 0.01))) nodes.add(end);
                }
                Vec3d teleport = pearl && visible && first.side() == Direction.UP && terrain.landing(launch, from)
                        ? from : null;
                return new Prediction(launch.id, launch.uuid, launch.kind, launch.source, launch.origin, v.normalize().negate(),
                        end, teleport, first.time(), v.length(), risk, List.copyOf(nodes));
            }
            if (!left && !launch.kind.persistent()) left = departed(launch, bodies, player, path, to, v, t + 1);
            from = to;
            if (launch.kind.persistent()) v = ArrowBallistics.nextVelocity(v);
        }
        if (!whole) return null;
        return new Prediction(launch.id, launch.uuid, launch.kind, launch.source, launch.origin, v.normalize().negate(),
                null, null, nodes.size() - 1, v.length(), Risk.NONE, List.copyOf(nodes));
    }
}
