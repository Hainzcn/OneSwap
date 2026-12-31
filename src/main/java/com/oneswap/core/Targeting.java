package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** 提供客户端视线、碰撞箱角度和位移查询。珍珠锁定只接受可见的非队友玩家。 */
final class Targeting {
    private Targeting() {
    }

    static PlayerEntity acquire(MinecraftClient mc, double range, double angle) {
        Vec3d eye = mc.player.getEyePos();
        Vec3d look = mc.player.getRotationVector();
        double minimum = Math.cos(Math.toRadians(angle));
        double best = minimum;
        PlayerEntity result = null;
        for (PlayerEntity target : mc.world.getPlayers()) {
            Vec3d delta = target.getBoundingBox().getCenter().subtract(eye);
            double alignment = look.dotProduct(delta.normalize());
            if (alignment < minimum) {
                continue;
            }
            double score = alignment + (EnemyMarks.preferred(target) ? 1 : 0);
            if (score > best && visible(mc, target, range)) {
                best = score;
                result = target;
            }
        }
        return result;
    }

    record Hits(Set<UUID> ids, LivingEntity nearest) {}

    /** 前排实体不截断后排候选。投影标注框可能已偏离当前碰撞箱。 */
    static Hits crosshairHits(MinecraftClient mc, Set<UUID> frames) {
        var player = mc.player;
        Vec3d eye = player.getEyePos();
        Vec3d end = eye.add(player.getRotationVector().multiply(TargetScan.RANGE));
        var bounds = new Box(eye, end).expand(1e-5);
        var candidates = mc.world.getEntitiesByClass(LivingEntity.class, bounds, e -> e != player);
        for (UUID id : frames) {
            if (mc.world.getEntity(id) instanceof LivingEntity e && !bounds.intersects(e.getBoundingBox())) {
                candidates.add(e);
            }
        }
        var hits = new HashSet<UUID>();
        LivingEntity nearest = null;
        double best = Double.POSITIVE_INFINITY;
        for (var e : candidates) {
            if (!e.canHit() || player.isTeammate(e)) continue;
            var box = e.getBoundingBox();
            var point = hitPoint(eye, end, box, frames.contains(e.getUuid()));
            if (point == null || !TargetScan.renderable(mc, e) || !open(mc, eye, point)) continue;
            boolean body = box.contains(eye) || box.raycast(eye, end).isPresent();
            if (!MarkerPolicy.allowed(mc, e, body || TargetLock.contains(e.getUuid()))) continue;
            hits.add(e.getUuid());
            double distance = box.squaredMagnitude(eye);
            if (distance < best) {
                best = distance;
                nearest = e;
            }
        }
        return new Hits(hits, nearest);
    }

    static Vec3d hitPoint(Vec3d eye, Vec3d end, Box box, boolean frame) {
        if (box.contains(eye)) return eye;
        return box.raycast(eye, end).orElseGet(() -> frame ? box.getCenter() : null);
    }

    static boolean opponent(PlayerEntity observer, Entity target) {
        return target != observer && target.isAlive() && !target.isRemoved() && !target.isSpectator()
                && !observer.isTeammate(target);
    }

    static boolean visible(MinecraftClient mc, LivingEntity target, double range) {
        return target != null && target.getEntityWorld() == mc.world && opponent(mc.player, target)
                && !target.isInvisibleTo(mc.player) && mc.player.squaredDistanceTo(target) <= range * range
                && mc.player.canSee(target);
    }

    static Vec3d movement(Entity entity) {
        Vec3d delta = entity.getEntityPos().subtract(entity.lastX, entity.lastY, entity.lastZ);
        return delta.lengthSquared() > 16 ? Vec3d.ZERO : delta;
    }

    static Vec3d carry(ClientPlayerEntity player) {
        Vec3d delta = movement(player);
        return player.isOnGround() ? new Vec3d(delta.x, 0, delta.z) : delta;
    }

    static Vec3d lead(PlayerEntity target) {
        Vec3d motion = movement(target);
        return motion.horizontalLengthSquared() <= 1 ? motion : Vec3d.ZERO;
    }

    static boolean open(MinecraftClient mc, Vec3d eye, Vec3d point) {
        return mc.world.raycast(new RaycastContext(eye, point, RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE, mc.player)).getType() == HitResult.Type.MISS;
    }

    /** 整身轮廓没有深度裁剪。用分段包围盒保守覆盖从眼位到整个目标的视锥。 */
    static boolean unobstructed(MinecraftClient mc, Entity e) {
        Vec3d eye = mc.player.getEyePos();
        Box box = e.getBoundingBox();
        int count = (int) Math.ceil(eye.distanceTo(box.getCenter()) / 2);
        Box before = new Box(eye, eye);
        Vec3d min = box.getMinPos(), max = box.getMaxPos();
        for (int i = 1; i <= count; i++) {
            double f = (double) i / count;
            Box next = new Box(eye.lerp(min, f), eye.lerp(max, f));
            if (mc.world.getBlockCollisions(mc.player, before.union(next)).iterator().hasNext()) return false;
            before = next;
        }
        return true;
    }

    /** 射线未入箱时，最大方向余弦在十二条棱的端点或驻点。 */
    static double angle(Vec3d eye, Vec3d look, Box box) {
        if (box.contains(eye) || box.raycast(eye, eye.add(look.multiply(128))).isPresent()) return 0;
        double best = -1;
        for (int i = 0; i < 8; i++) {
            double x = ((i & 1) == 0 ? box.minX : box.maxX) - eye.x;
            double y = ((i & 2) == 0 ? box.minY : box.maxY) - eye.y;
            double z = ((i & 4) == 0 ? box.minZ : box.maxZ) - eye.z;
            double dot = x * look.x + y * look.y + z * look.z;
            double length = x * x + y * y + z * z;
            if (length < 1e-14) return 0;
            best = Math.max(best, dot / Math.sqrt(length));
            if ((i & 1) == 0) best = Math.max(best, edge(dot, length, look.x, x, box.getLengthX()));
            if ((i & 2) == 0) best = Math.max(best, edge(dot, length, look.y, y, box.getLengthY()));
            if ((i & 4) == 0) best = Math.max(best, edge(dot, length, look.z, z, box.getLengthZ()));
        }
        return Math.toDegrees(Math.acos(Math.clamp(best, -1, 1)));
    }

    private static double edge(double dot, double length, double axis, double start, double size) {
        double t = (axis * length - start * dot) / (dot - start * axis);
        return t > 0 && t < size ? (dot + t * axis) / Math.sqrt(length + t * (2 * start + t)) : -1;
    }
}
