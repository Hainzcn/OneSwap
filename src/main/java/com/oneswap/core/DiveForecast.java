package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.IntFunction;

/** 给出下一段连续可行的收翼时刻。攻击起止时间属于这段内最后一次可行收翼，均以本刻为零。 */
public final class DiveForecast {
    static final int EQUIP_TICKS = 1;
    private static final int LIMIT = PlayerPath.HORIZON;

    public record Window(UUID target, int entityId, int firstDetach, int lastDetach, double enter, double exit) {}
    record Branch(MaceReach reach, boolean landed) {}

    private final MinecraftClient mc;
    private final PlayerPath glide;
    private final double threshold;
    private final int last;
    private final double[] fall = new double[LIMIT + 1];
    private final Branch[] branches = new Branch[LIMIT + 1];
    private final Corridor corridor;

    DiveForecast(MinecraftClient mc, double threshold) {
        this.mc = mc;
        this.threshold = Math.max(1.5, threshold);
        glide = PlayerPath.of(mc);
        fall[0] = mc.player.fallDistance;
        int end = 0;
        for (int t = 1; t < LIMIT; t++) {
            var frame = glide.at(t);
            if (!frame.reliable() || frame.grounded() || frame.carry().y >= 0
                    || glide.at(0).feet().y - frame.feet().y > TargetScan.RANGE) break;
            fall[t] = limitedFall(fall[t - 1], glide.at(t - 1).velocity().y) - frame.carry().y;
            end = t;
        }
        last = end;
        corridor = corridor(glide, last, PlayerPath.airControl(mc.player), mc.player.getEntityInteractionRange(),
                mc.player.getEyeHeight(EntityPose.STANDING));
    }

    record Corridor(Box bounds, Box[] releases) {
        boolean candidate(Box target, Vec3d motion) {
            // 观测时目标可能正处于跳跃顶点，竖直方向等到有完整轨迹再筛选。
            var swept = target.stretch(motion.multiply(LIMIT, 0, LIMIT)).expand(0, TargetScan.RANGE, 0);
            if (!bounds.intersects(swept)) return false;
            for (var region : releases) if (region.intersects(swept)) return true;
            return false;
        }
    }

    /** 碰墙可能分别截断任一轴，惯性和持续输入按各自的最大位移扩展。 */
    static Corridor corridor(PlayerPath glide, int last, Vec3d control, double range, double eyeHeight) {
        var releases = new Box[last + 1];
        var start = glide.at(0).feet();
        Box area = new Box(start, start);
        double drag = LandingPhysics.AIR_DRAG;
        for (int wait = 0; wait <= last; wait++) {
            var frame = glide.at(wait);
            int steps = LIMIT - wait;
            double carry = (1 - Math.pow(drag, steps)) / (1 - drag);
            double steer = (steps - drag * carry) / (1 - drag);
            var eye = frame.feet().add(0, eyeHeight, 0);
            var inertia = frame.velocity().multiply(carry, 0, carry);
            releases[wait] = new Box(eye, eye.add(inertia)).stretch(control.multiply(steer))
                    .stretch(0, -TargetScan.RANGE, 0).expand(range + 1e-6);
            area = area.union(releases[wait]);
        }
        return new Corridor(area, releases);
    }

    boolean candidate(Box target, Vec3d motion) {
        return corridor.candidate(target, motion);
    }

    // LivingEntity.tickGliding 在移动和检查鞘翅之前调用 Entity.limitFallDistance。
    static double limitedFall(double fall, double verticalVelocity) {
        return verticalVelocity > -0.5 ? Math.min(fall, 1) : fall;
    }

    boolean reliable(Window window, LivingEntity target) {
        var estimate = TargetTrack.get(mc, target).estimate();
        return branch(window.lastDetach()).landed && !estimate.snap()
                && estimate.spread(window.enter()) <= mc.player.getEntityInteractionRange() * 0.5;
    }

    Window solve(LivingEntity target) {
        var track = TargetTrack.get(mc, target);
        var box = target.getBoundingBox();
        var swept = track.swept(box, LIMIT);
        return nextWindow(target.getUuid(), target.getId(), box, track, last,
                wait -> corridor.releases[wait].intersects(swept) ? branch(wait) : null,
                (eye, point) -> ProjectilePath.clear(mc, eye, point, target));
    }

    static Window nextWindow(UUID id, int entityId, Box box, TargetTrack.Forecast target, int last,
                             IntFunction<Branch> branches, BiPredicate<Vec3d, Vec3d> clear) {
        int first = -1;
        Window result = null;
        var center = box.getCenter();
        for (int wait = 0; wait <= last; wait++) {
            var branch = branches.apply(wait);
            int start = wait + EQUIP_TICKS;
            var hit = branch == null || branch.reach == null ? null
                    : branch.reach.window(box, t -> target.centerAt(t + start).subtract(center), clear);
            if (hit == null) {
                if (result != null) break;
                continue;
            }
            if (first < 0) first = wait;
            result = new Window(id, entityId, first, wait, start + hit.enter(), start + hit.exit());
        }
        return result;
    }

    private Branch branch(int wait) {
        if (branches[wait] != null) return branches[wait];
        var path = glide.folded(mc, wait);
        if (path == null) return branches[wait] = new Branch(null, false);
        var eyes = new ArrayList<Vec3d>();
        boolean landed = false;
        for (int t = EQUIP_TICKS; t + wait <= LIMIT; t++) {
            var frame = path.at(t);
            if (!frame.reliable()) break;
            if (frame.grounded()) {
                landed = true;
                break;
            }
            if (frame.carry().y >= 0 || glide.at(0).feet().y - frame.feet().y > TargetScan.RANGE) break;
            eyes.add(frame.eye());
        }
        if (eyes.isEmpty()) return branches[wait] = new Branch(null, landed);
        var release = glide.at(wait);
        double drop = limitedFall(fall[wait], release.velocity().y) + release.feet().y - path.at(EQUIP_TICKS).feet().y;
        var reach = new MaceReach(eyes, mc.player.getEntityInteractionRange(), threshold - drop);
        return branches[wait] = new Branch(reach, landed);
    }
}
