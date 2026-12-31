package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

/** 空气模型不适用于液体、未加载区块和已被其他碰撞箱截断的线段。 */
final class ProjectilePath {
    private ProjectilePath() {
    }

    enum Type { BLOCK, ENTITY, UNKNOWN }
    record Hit(Type type, UUID entity, Vec3d position, double time) {}
    record Approach(double distance, double time) {}
    record Trace(Hit hit, List<Vec3d> path, Map<UUID, Approach> approaches, double impactSpeed) {
        static final Trace EMPTY = new Trace(null, List.of(), Map.of(), 0);
    }

    record Launch(Vec3d direction, UUID target, TargetTrack.Forecast forecast) {
        static Launch of(Vec3d look, UUID target, ArrowAim.Prediction prediction) {
            return prediction == null ? new Launch(look, null, null)
                    : new Launch(prediction.solution().direction(), target, prediction.target());
        }

        Body body(UUID id, Box box, Vec3d velocity, TargetTrack.Forecast current) {
            var path = id.equals(target) ? forecast : current;
            var aligned = path == null ? box : box.offset(path.center(0).subtract(box.getCenter()));
            return new Body(id, aligned, velocity, path);
        }
    }

    record Body(UUID id, Box box, Vec3d velocity, TargetTrack.Forecast track) {
        Box at(int tick) {
            return track == null ? box.offset(velocity.multiply(tick))
                    : box.offset(track.center(tick).subtract(track.center(0)));
        }

        Vec3d step(int tick) {
            return track == null ? velocity : track.center(tick + 1).subtract(track.center(tick));
        }
    }

    /** 在移动参考系中最小化到箱体的距离平方。导数单调，最后一段只搜索到首次碰撞。 */
    static Approach closest(Approach prior, Box box, Vec3d from, Vec3d step, int tick, double duration) {
        double lo = 0, hi = duration;
        for (int i = 0; i < 12; i++) {
            double t = (lo + hi) * 0.5;
            double slope = gap(from.x + t * step.x, box.minX, box.maxX) * step.x
                    + gap(from.y + t * step.y, box.minY, box.maxY) * step.y
                    + gap(from.z + t * step.z, box.minZ, box.maxZ) * step.z;
            if (slope < 0) lo = t;
            else hi = t;
        }
        double t = lo == 0 ? 0 : hi;
        double distance = Math.sqrt(box.squaredMagnitude(from.add(step.multiply(t))));
        return prior != null && prior.distance <= distance ? prior : new Approach(distance, tick + t);
    }

    private static double gap(double x, double min, double max) {
        return x - Math.clamp(x, min, max);
    }

    static Hit obstruction(MinecraftClient mc, Vec3d from, Vec3d to, int tick) {
        BlockPos block = BlockPos.ofFloored(to);
        if (!mc.world.getChunkManager().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)
                || !mc.world.getWorldBorder().contains(block)) {
            return new Hit(Type.UNKNOWN, null, from, tick);
        }
        RaycastContext ray = new RaycastContext(from, to, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.ANY, mc.player);
        var hit = mc.world.raycast(ray);
        if (hit.getType() == HitResult.Type.MISS) return null;
        var type = mc.world.getFluidState(hit.getBlockPos()).isEmpty() ? Type.BLOCK : Type.UNKNOWN;
        return new Hit(type, null, hit.getPos(), tick + fraction(from, to, hit.getPos()));
    }

    private static double fraction(Vec3d from, Vec3d to, Vec3d point) {
        return Math.sqrt(from.squaredDistanceTo(point) / Math.max(1e-15, from.squaredDistanceTo(to)));
    }

    /** 在碰撞箱的运动参考系求入射时间，返回世界坐标。同一时刻方块优先。 */
    static Hit nearer(Hit first, Vec3d from, Vec3d to, int tick, UUID id, Box start, Vec3d movement) {
        Vec3d end = to.subtract(movement);
        Vec3d entry = entry(start, from, end);
        if (entry == null) return first;
        double t = fraction(from, end, entry);
        return first != null && first.time <= tick + t ? first
                : new Hit(Type.ENTITY, id, from.lerp(to, t), tick + t);
    }

    /** 阻力不改变水平朝向。线性移动的碰撞箱在整个飞行期内均不可能接触水平线段时，省略逐段求交。 */
    record Corridor(Vec3d origin, double dx, double dz) {
        static Corridor of(Vec3d origin, Vec3d velocity) {
            double scale = ArrowBallistics.reach(ArrowBallistics.MAX_TICKS, 1);
            return new Corridor(origin, velocity.x * scale, velocity.z * scale);
        }

        boolean intersects(Box box, Vec3d motion) {
            double margin = ArrowBallistics.margin(ArrowBallistics.MAX_TICKS) + 1e-6;
            double mx = motion.x * ArrowBallistics.MAX_TICKS;
            double mz = motion.z * ArrowBallistics.MAX_TICKS;
            double x0 = box.minX - origin.x + Math.min(0, mx) - margin;
            double x1 = box.maxX - origin.x + Math.max(0, mx) + margin;
            double z0 = box.minZ - origin.z + Math.min(0, mz) - margin;
            double z1 = box.maxZ - origin.z + Math.max(0, mz) + margin;
            if (x0 > Math.max(0, dx) || x1 < Math.min(0, dx)
                    || z0 > Math.max(0, dz) || z1 < Math.min(0, dz)) return false;
            return Math.abs((x0 + x1) * dz - (z0 + z1) * dx)
                    <= (x1 - x0) * Math.abs(dz) + (z1 - z0) * Math.abs(dx) + 1e-8;
        }
    }

    static List<Body> bodies(MinecraftClient mc, Launch launch, Set<UUID> targets) {
        var bodies = new ArrayList<Body>();
        for (Entity e : mc.world.getEntities()) {
            if (e == mc.player || !e.canBeHitByProjectile() || e.isRemoved() || e.isSpectator()) continue;
            Box box = e.getBoundingBox();
            Vec3d velocity = Targeting.movement(e);
            if (targets.contains(e.getUuid()) && e instanceof LivingEntity living) {
                var motion = TargetTrack.motion(mc, living);
                box = box.offset(motion.position().subtract(e.getEntityPos()));
                velocity = motion.velocity();
            }
            bodies.add(launch.body(e.getUuid(), box, velocity, TargetTrack.current(e, mc.player.age)));
        }
        return bodies;
    }

    static Hit first(Hit first, List<Body> bodies, Vec3d from, Vec3d to, int tick, double margin, UUID exempt) {
        Box segment = new Box(from, to).expand(margin + 1e-6);
        for (Body body : bodies) {
            if (body.id.equals(exempt) || body.track == null && !overlaps(segment, body.box, body.velocity, tick)) continue;
            first = nearer(first, from, to, tick, body.id, body.at(tick).expand(margin), body.step(tick));
        }
        return first;
    }

    static Trace trace(MinecraftClient mc, ArrowBallistics arrow, Vec3d direction, List<Body> scene,
                       boolean draw, Set<UUID> targets, int limit) {
        if (arrow.speed() <= 0) return Trace.EMPTY;
        Vec3d velocity = arrow.carry().add(direction.multiply(arrow.speed()));
        var corridor = Corridor.of(arrow.origin(), velocity);
        var bodies = new ArrayList<Body>();
        var watched = new ArrayList<Body>();
        var approaches = new HashMap<UUID, Approach>();
        for (Body body : scene) {
            if (targets.contains(body.id)) watched.add(body);
            if (body.track != null || corridor.intersects(body.box, body.velocity)) bodies.add(body);
        }
        List<Vec3d> path = draw ? new ArrayList<>() : List.of();
        Vec3d from = arrow.origin();
        Hit first = null;
        if (draw) path.add(from);
        for (int tick = 0; tick < Math.min(ArrowBallistics.MAX_TICKS, limit); tick++) {
            Vec3d to = from.add(velocity);
            first = obstruction(mc, from, to, tick);
            double margin = ArrowBallistics.margin(tick + 1);
            first = first(first, bodies, from, to, tick, margin, null);
            for (Body body : watched) {
                Approach best = approaches.get(body.id);
                if (first != null && body.id.equals(first.entity)) {
                    approaches.put(body.id, new Approach(0, first.time));
                } else {
                    approaches.put(body.id, closest(best, body.at(tick).expand(margin), from,
                            velocity.subtract(body.step(tick)), tick, first == null ? 1 : first.time - tick));
                }
            }
            if (draw) path.add(first == null ? to : first.position);
            if (first != null) break;
            from = to;
            velocity = ArrowBallistics.nextVelocity(velocity);
        }
        return new Trace(first, List.copyOf(path), Map.copyOf(approaches), velocity.length());
    }

    private static boolean overlaps(Box path, Box box, Vec3d v, int t) {
        return path.intersects(box.minX + v.x * t + Math.min(0, v.x), box.minY + v.y * t + Math.min(0, v.y),
                box.minZ + v.z * t + Math.min(0, v.z), box.maxX + v.x * t + Math.max(0, v.x),
                box.maxY + v.y * t + Math.max(0, v.y), box.maxZ + v.z * t + Math.max(0, v.z));
    }

    private static Vec3d entry(Box box, Vec3d from, Vec3d to) {
        return box.contains(from) ? from : box.raycast(from, to).orElse(null);
    }

    static boolean clear(MinecraftClient mc, Vec3d from, Vec3d to, Entity ignored) {
        return obstruction(mc, from, to, 0) == null && obstacles(mc, new Box(from, to).expand(0.3), ignored)
                .stream().noneMatch(entity -> intersects(entity, from, to));
    }

    private static boolean intersects(Entity entity, Vec3d from, Vec3d to) {
        return entry(entity.getBoundingBox().expand(0.15), from, to) != null;
    }

    private static List<Entity> obstacles(MinecraftClient mc, Box bounds, Entity ignored) {
        return mc.world.getOtherEntities(mc.player, bounds, e -> e != ignored && e.canBeHitByProjectile());
    }

    /** 主瞄点允许持续跟踪被生物挡住的目标。实体是否挡箭由准星弹道单独判定。 */
    static BiPredicate<Vec3d, Vec3d> ranged(MinecraftClient mc, Entity ignored, boolean trackThroughCrowd) {
        Map<BlockPos, List<Entity>> cache = new HashMap<>();
        return (from, to) -> {
            if (from.squaredDistanceTo(to) > 36) {
                return clear(mc, from, to, ignored);
            }
            if (obstruction(mc, from, to, 0) != null) {
                return false;
            }
            BlockPos cell = BlockPos.ofFloored(from.multiply(0.125));
            var nearby = cache.computeIfAbsent(cell, key -> {
                Vec3d center = Vec3d.ofCenter(key).multiply(8);
                return obstacles(mc, Box.of(center, 21, 21, 21), ignored);
            });
            for (Entity entity : nearby) {
                if (trackThroughCrowd && entity instanceof LivingEntity) continue;
                if (intersects(entity, from, to)) {
                    return false;
                }
            }
            return true;
        };
    }

    static boolean pearlClear(MinecraftClient mc, PearlBallistics.Pearl pearl, int ticks, Entity ignored) {
        for (int i = 0; i < ticks; i++) {
            PearlBallistics.Pearl next = pearl.next();
            if (!clear(mc, pearl.position(), next.position(), ignored)) {
                return false;
            }
            pearl = next;
        }
        Vec3d offset = pearl.position().subtract(mc.player.getEntityPos());
        return mc.world.isSpaceEmpty(mc.player, mc.player.getBoundingBox().offset(offset));
    }
}
