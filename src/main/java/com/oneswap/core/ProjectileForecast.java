package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.mixin.PersistentProjectileAccessor;
import com.oneswap.mixin.ProjectileAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.projectile.AbstractWindChargeEntity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.entity.projectile.TridentEntity;
import net.minecraft.entity.projectile.thrown.EnderPearlEntity;
import net.minecraft.item.Items;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** 按本刻实际弹体重建。风险消费者共享首碰和到达时间，关闭绘制时不分配轨迹节点。 */
public final class ProjectileForecast {
    public enum Kind { PEARL, ARROW, TRIDENT, WIND }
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
        boolean draws(Kind kind) { return kind == Kind.PEARL ? pearls : paths || warnings; }
    }

    record Launch(int id, UUID uuid, Kind kind, Source source, Vec3d origin, Vec3d velocity,
                  int age, UUID owner, boolean leftOwner, Box body) {}

    interface Terrain {
        ProjectilePath.Hit block(Vec3d from, Vec3d to, int tick);

        default boolean clear(Vec3d from, Vec3d to) { return true; }
        default boolean landing(Vec3d from, Vec3d to) { return false; }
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
        if (e instanceof AbstractWindChargeEntity) return Kind.WIND;
        if (!(e instanceof PersistentProjectileEntity arrow) || arrow.isNoClip()
                || ((PersistentProjectileAccessor) arrow).oneswap$isInGround()) return null;
        if (e instanceof TridentEntity) return Kind.TRIDENT;
        return e.getType() == EntityType.ARROW || e.getType() == EntityType.SPECTRAL_ARROW ? Kind.ARROW : null;
    }

    public static List<Prediction> observe(MinecraftClient mc) {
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
                    pearl.velocity(), 0, player.getUuid(), false, Box.of(pearl.position(), 0.25, 0.25, 0.25)));
        }
        for (var entity : mc.world.getEntities()) {
            if (!(entity instanceof ProjectileEntity e) || e.isRemoved() || e.isTouchingWater() || e.isInLava()
                    || e.getVelocity().lengthSquared() < 1e-8 || e.squaredDistanceTo(player) > 96 * 96) continue;
            Kind kind = type(e);
            if (kind == null || (kind == Kind.PEARL ? !options.pearls : !options.paths && !options.warnings && !options.guard)) continue;
            Entity owner = e.getOwner();
            Source source = source(owner == player, owner != null && player.isTeammate(owner),
                    owner != null && (ThreatTracker.isThreat(owner, player, cfg.hostilePlayerTracking)
                            || DamageLedger.INSTANCE.attackedBy(owner.getUuid())));
            if (source == Source.TEAM || source == Source.SELF && kind != Kind.PEARL) continue;
            if (source != Source.SELF && (e.isInvisibleTo(player) || !Targeting.open(mc, eye, e.getEntityPos()))) continue;
            if (kind != Kind.PEARL && !approaching(e.getEntityPos().subtract(eye), e.getVelocity(), player.getVelocity())) continue;
            launches.add(new Launch(e.getId(), e.getUuid(), kind, source, e.getEntityPos(), e.getVelocity(), e.age,
                    owner == null ? null : owner.getUuid(), ((ProjectileAccessor) e).oneswap$leftOwner(), e.getBoundingBox()));
        }
        if (launches.isEmpty()) return List.of();
        var scene = ProjectilePath.bodies(mc, new ProjectilePath.Launch(Vec3d.ZERO, null, null), java.util.Set.of());
        var terrain = new Terrain() {
            public ProjectilePath.Hit block(Vec3d from, Vec3d to, int tick) {
                return ProjectilePath.obstruction(mc, from, to, tick);
            }

            public boolean clear(Vec3d from, Vec3d to) {
                return Targeting.open(mc, from, to);
            }

            public boolean landing(Vec3d from, Vec3d to) {
                var contact = mc.world.raycast(new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER,
                        RaycastContext.FluidHandling.NONE, player));
                return contact.getType() == HitResult.Type.BLOCK && contact.getSide() == Direction.UP
                        && mc.world.isSpaceEmpty(player, player.getBoundingBox().offset(from.subtract(player.getEntityPos())));
            }
        };
        var results = new ArrayList<Prediction>();
        for (var launch : launches) {
            var bodies = new ArrayList<ProjectilePath.Body>();
            for (var body : scene) {
                if (body.id().equals(launch.uuid)) continue;
                if (launch.kind == Kind.WIND) {
                    var e = mc.world.getEntity(body.id());
                    if (e instanceof AbstractWindChargeEntity || e != null && e.getType() == EntityType.END_CRYSTAL) continue;
                }
                bodies.add(body);
            }
            var result = solve(launch, bodies, player.getUuid(), PlayerPath.of(mc), terrain, options);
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

    static Prediction solve(Launch launch, List<ProjectilePath.Body> bodies, UUID player, PlayerPath path,
                            Terrain terrain, Options options) {
        boolean pearl = launch.kind == Kind.PEARL;
        boolean draw = options.draws(launch.kind);
        Vec3d from = launch.origin;
        Vec3d v = launch.velocity;
        boolean visible = draw;
        var nodes = draw ? new ArrayList<Vec3d>() : null;
        if (draw) nodes.add(from);
        boolean left = launch.leftOwner;
        Box owner = null;
        if (!left) {
            if (player.equals(launch.owner)) owner = path.at(0).body();
            else for (var body : bodies) if (body.id().equals(launch.owner)) owner = body.box();
        }
        int limit = pearl ? 80 : 36;
        for (int t = 0; t < limit; t++) {
            if (pearl) v = new PearlBallistics.Pearl(from, v, launch.age + t).next().velocity();
            Vec3d to = from.add(v);
            var block = terrain.block(from, to, t);
            if (!left) left = owner == null || !launch.body.offset(from.subtract(launch.origin)).stretch(v).expand(1).intersects(owner);
            double margin = ArrowBallistics.margin(launch.age + t + (pearl ? 0 : 1));
            var first = ProjectilePath.first(block, bodies, from, to, t, margin, left ? null : launch.owner);
            PlayerPath.Frame self = null;
            if (left || !player.equals(launch.owner)) {
                self = path.at(t);
                var next = path.at(t + 1);
                if (!next.reliable() && !pearl) break;
                if (next.reliable()) first = ProjectilePath.nearer(first, from, to, t, player,
                        self.body().expand(margin), next.feet().subtract(self.feet()));
            }
            if (first != null && first.type() == ProjectilePath.Type.UNKNOWN) break;
            Vec3d end = first == null ? to : first.position();
            if (visible && terrain.clear(path.at(0).eye(), end.lerp(from, 0.01))) nodes.add(end);
            else visible = false;
            if (first != null) {
                Risk risk = Risk.NONE;
                if (!pearl && player.equals(first.entity())) risk = Risk.DIRECT;
                if (launch.kind == Kind.WIND && risk == Risk.NONE && self != null
                        && self.body().squaredMagnitude(first.position()) < 3.5 * 3.5
                        && terrain.clear(self.eye(), first.position().lerp(from, 0.01))) risk = Risk.BLAST;
                Vec3d teleport = pearl && first.type() == ProjectilePath.Type.BLOCK && terrain.landing(from, to) ? from : null;
                return result(launch, options, nodes, first.position(), visible ? teleport : null, first.time(), v, risk);
            }
            from = to;
            if (launch.kind == Kind.ARROW || launch.kind == Kind.TRIDENT) v = ArrowBallistics.nextVelocity(v);
        }
        return result(launch, options, nodes, null, null, nodes == null ? 0 : nodes.size() - 1, v, Risk.NONE);
    }

    private static Prediction result(Launch l, Options options, List<Vec3d> nodes, Vec3d impact, Vec3d teleport,
                                     double time, Vec3d velocity, Risk risk) {
        boolean whole = l.kind == Kind.PEARL ? options.pearls : options.paths;
        if (!whole && risk == Risk.NONE) return null;
        List<Vec3d> path = nodes == null ? List.of()
                : List.copyOf(nodes.subList(whole ? 0 : Math.max(0, nodes.size() - 4), nodes.size()));
        return new Prediction(l.id, l.uuid, l.kind, l.source, l.origin, velocity.normalize().negate(), impact,
                teleport, time, velocity.length(), risk, path);
    }
}
