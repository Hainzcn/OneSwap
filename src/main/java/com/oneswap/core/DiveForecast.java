package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.IntFunction;

/** 同一逻辑刻的候选共用滑翔与各收翼时刻的落体轨迹。窗口中的刻数不含界面反应提前量。 */
public final class DiveForecast {
    static final int EQUIP_TICKS = 1;
    private static final int LIMIT = 80;

    public record Window(UUID target, int entityId, int detachIn, double enter, double exit) {}
    public record Segment(Vec3d from, Vec3d to) {}
    public record Preview(Vec3d gliding, Vec3d folded, List<Segment> coverage) {}
    record Branch(MaceReach reach, Vec3d landing, Vec3d lastEye) {}

    private final MinecraftClient mc;
    private final PlayerPath glide;
    private final double threshold;
    private final int last;
    private final double[] fall = new double[LIMIT + 1];
    private final Branch[] branches = new Branch[LIMIT + 1];
    private final Vec3d landing;

    DiveForecast(MinecraftClient mc, double threshold) {
        this.mc = mc;
        this.threshold = Math.max(1.5, threshold);
        glide = PlayerPath.of(mc);
        fall[0] = mc.player.fallDistance;
        int end = 0;
        Vec3d ground = null;
        for (int t = 1; t <= LIMIT; t++) {
            var frame = glide.at(t);
            if (!frame.reliable()) break;
            if (frame.grounded()) {
                ground = frame.feet();
                break;
            }
            if (frame.carry().y >= 0 || glide.at(0).feet().y - frame.feet().y > TargetScan.RANGE) break;
            fall[t] = limitedFall(fall[t - 1], glide.at(t - 1).velocity().y) - frame.carry().y;
            end = t;
        }
        landing = ground;
        last = end;
    }

    // LivingEntity.tickGliding 在移动和检查鞘翅之前调用 Entity.limitFallDistance。
    static double limitedFall(double fall, double verticalVelocity) {
        return verticalVelocity > -0.5 ? Math.min(fall, 1) : fall;
    }

    boolean reliable(Window window, LivingEntity target) {
        var estimate = TargetTrack.get(mc, target).estimate();
        return branch(window.detachIn()).landing != null && !estimate.snap()
                && estimate.spread(window.enter()) <= mc.player.getEntityInteractionRange() * 0.5;
    }

    Window solve(LivingEntity target) {
        var track = TargetTrack.get(mc, target);
        return latest(target.getUuid(), target.getId(), target.getBoundingBox(), track, last, this::branch,
                (eye, point) -> ProjectilePath.clear(mc, eye, point, target));
    }

    static Window latest(UUID id, int entityId, Box box, TargetTrack.Forecast target, int last,
                         IntFunction<Branch> branches, BiPredicate<Vec3d, Vec3d> clear) {
        for (int wait = last; wait >= 0; wait--) {
            var branch = branches.apply(wait);
            if (branch == null || branch.reach == null) continue;
            int start = wait + EQUIP_TICKS;
            var window = branch.reach.window(box, t -> target.centerAt(t + start).subtract(box.getCenter()), clear);
            if (window != null) return new Window(id, entityId, wait, start + window.enter(), start + window.exit());
        }
        return null;
    }

    private Branch branch(int wait) {
        if (branches[wait] != null) return branches[wait];
        var player = mc.player;
        var release = glide.at(wait);
        var feet = release.feet();
        var body = player.getDimensions(EntityPose.STANDING).getBoxAt(feet);
        if (!mc.world.isSpaceEmpty(player, body)) return branches[wait] = new Branch(null, null, null);
        double height = player.getEyeHeight(EntityPose.STANDING);
        var first = new PlayerPath.Frame(body, feet.add(0, height, 0), release.carry(),
                release.velocity(), false, true);
        var path = new PlayerPath(first, PlayerPath.falling(player.getFinalGravity()), PlayerPath.terrain(mc));
        var eyes = new ArrayList<Vec3d>();
        Vec3d ground = null;
        for (int t = 1; t + wait <= LIMIT; t++) {
            var frame = path.at(t);
            if (!frame.reliable()) break;
            if (frame.grounded()) {
                ground = frame.feet();
                break;
            }
            if (frame.carry().y >= 0 || glide.at(0).feet().y - frame.feet().y > TargetScan.RANGE) break;
            if (t >= EQUIP_TICKS) eyes.add(frame.eye());
        }
        if (eyes.isEmpty()) return branches[wait] = new Branch(null, ground, null);
        double drop = limitedFall(fall[wait], release.velocity().y) + feet.y - (eyes.getFirst().y - height);
        var reach = new MaceReach(eyes, player.getEntityInteractionRange(), threshold - drop);
        return branches[wait] = new Branch(reach, ground, eyes.getLast());
    }

    Preview preview(Window window) {
        var branch = branch(window == null ? 0 : window.detachIn());
        var folded = visible(branch.landing);
        var lines = new ArrayList<Segment>();
        if (folded != null && branch.lastEye != null) {
            Vec3d origin = branch.lastEye;
            double range = mc.player.getEntityInteractionRange();
            double dy = origin.y - folded.y;
            double radius = Math.sqrt(Math.max(0, range * range - dy * dy));
            for (int i = 0; radius > 0.1 && i < 16; i++) {
                double angle = i * Math.PI / 8;
                var a = edge(origin, folded, angle, radius, range);
                var b = edge(origin, folded, angle + 0.2, radius, range);
                if (a != null && b != null && Math.abs(a.y - b.y) < 0.45) lines.add(new Segment(a, b));
            }
        }
        return new Preview(visible(landing), folded, List.copyOf(lines));
    }

    private Vec3d edge(Vec3d eye, Vec3d feet, double angle, double radius, double range) {
        var point = new Vec3d(eye.x + Math.cos(angle) * radius, feet.y, eye.z + Math.sin(angle) * radius);
        var ground = mc.world.raycast(new RaycastContext(point.add(0, 0.65, 0), point.add(0, -0.65, 0),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.ANY, mc.player));
        Vec3d surface = ground.getPos().add(0, 0.025, 0);
        if (ground.getType() != HitResult.Type.BLOCK || ground.getSide() != Direction.UP
                || !mc.world.getFluidState(ground.getBlockPos()).isEmpty()
                || eye.distanceTo(surface) > range || !Targeting.open(mc, eye, surface)) return null;
        return visible(surface);
    }

    private Vec3d visible(Vec3d ground) {
        if (ground == null) return null;
        Vec3d point = ground.add(0, 0.025, 0);
        return Targeting.open(mc, mc.player.getEyePos(), point) ? point : null;
    }
}
