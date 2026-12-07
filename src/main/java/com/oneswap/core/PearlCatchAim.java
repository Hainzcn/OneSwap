package com.oneswap.core;

import net.minecraft.entity.EntityDimensions;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 按原版珍珠的逐 tick 碰撞检测选择风弹朝向。 */
final class PearlCatchAim {
    private static final double PEARL_GRAVITY = 0.03;
    private static final double PEARL_DRAG = 0.99;
    private static final double WIND_CHARGE_SPEED = 1.5;
    // AbstractWindChargeEntity 的箱底相对实体坐标下移 0.15 格。
    private static final Box WIND_BOX = EntityDimensions.fixed(0.3125f, 0.3125f).getBoxAt(0.0, -0.15f, 0.0);
    private static final double WIND_SPREAD = WIND_CHARGE_SPEED * 0.0172275;
    private static final int MAX_FLIGHT_TICKS = 40;
    private static final int[] PHASE_OFFSETS = {0, -1, 1};
    private static final int[] PHASE_WEIGHTS = {2, 1, 1};
    private static final double[] AIM_FRACTIONS = {0.5, 0.25, 0.75, 0.0, 1.0};
    private static final List<Vec3d> SPREAD_SAMPLES = spreadSamples();
    private static final int MAX_SCORE = SPREAD_SAMPLES.size() * Arrays.stream(PHASE_WEIGHTS).sum();

    private PearlCatchAim() {
    }

    static Vec3d direction(Vec3d origin, Vec3d carry, Vec3d position, Vec3d velocity,
                           int pearlAge, int ticksSinceThrow) {
        int lead = Math.max(0, ticksSinceThrow - pearlAge);
        Vec3d[] path = new Vec3d[lead + MAX_FLIGHT_TICKS + 4];
        path[0] = position.subtract(velocity);
        path[1] = position;
        for (int i = 2; i < path.length; i++) {
            velocity = velocity.add(0.0, -PEARL_GRAVITY, 0.0).multiply(PEARL_DRAG);
            path[i] = path[i - 1].add(velocity);
        }

        // 珍珠先于后来生成的风弹 tick，检测时风弹仍在上一 tick 的位置。
        // 碰撞余量来自发起检测的珍珠年龄。
        List<List<Encounter>> phases = new ArrayList<>();
        for (int offset : PHASE_OFFSETS) {
            List<Encounter> encounters = new ArrayList<>();
            phases.add(encounters);
            int start = Math.max(1 - pearlAge, 1 + lead + offset);
            for (int flight = 0; flight <= MAX_FLIGHT_TICKS; flight++) {
                int step = start + flight;
                Box hitBox = WIND_BOX.expand(MathHelper.clamp((pearlAge + step - 2) / 20.0f, 0.0f, 0.3f));
                Vec3d drift = origin.add(carry.multiply(flight));
                Vec3d from = path[step].subtract(drift);
                Vec3d to = path[step + 1].subtract(drift);
                if (canReach(from, to, hitBox, WIND_CHARGE_SPEED * flight, WIND_SPREAD * flight)) {
                    encounters.add(new Encounter(flight, from, to, hitBox));
                }
            }
        }

        Vec3d best = new Vec3d(0.0, 1.0, 0.0);
        int bestScore = score(best, phases);
        if (bestScore == MAX_SCORE) {
            return best;
        }
        for (List<Encounter> encounters : phases) {
            for (Encounter encounter : encounters) {
                if (encounter.flight() == 0) {
                    continue;
                }
                Vec3d center = encounter.box().getCenter();
                for (double fraction : AIM_FRACTIONS) {
                    Vec3d offset = encounter.from().lerp(encounter.to(), fraction).subtract(center);
                    if (offset.lengthSquared() == 0.0) {
                        continue;
                    }
                    Vec3d candidate = offset.normalize();
                    int score = score(candidate, phases);
                    if (score == MAX_SCORE) {
                        return candidate;
                    }
                    if (score > bestScore) {
                        best = candidate;
                        bestScore = score;
                    }
                }
            }
        }
        return best;
    }

    private static boolean canReach(Vec3d from, Vec3d to, Box box, double range, double spread) {
        Vec3d segment = to.subtract(from);
        double along = segment.lengthSquared() == 0.0 ? 0.0
                : MathHelper.clamp(-from.dotProduct(segment) / segment.lengthSquared(), 0.0, 1.0);
        double nearest = from.add(segment.multiply(along)).length();
        double farthest = Math.max(from.length(), to.length());
        double padding = new Vec3d(box.getLengthX(), box.getLengthY(), box.getLengthZ()).length() / 2.0
                + box.getCenter().length() + Math.sqrt(3.0) * spread;
        return nearest <= range + padding && farthest >= range - padding;
    }

    private static int score(Vec3d aim, List<List<Encounter>> phases) {
        int hits = 0;
        Vec3d nominal = aim.multiply(WIND_CHARGE_SPEED);
        for (Vec3d sample : SPREAD_SAMPLES) {
            Vec3d velocity = nominal.add(sample);
            for (int phase = 0; phase < phases.size(); phase++) {
                for (Encounter encounter : phases.get(phase)) {
                    Box box = encounter.box().offset(velocity.multiply(encounter.flight()));
                    if (box.raycast(encounter.from(), encounter.to()).isPresent()) {
                        hits += PHASE_WEIGHTS[phase];
                        break;
                    }
                }
            }
        }
        return hits;
    }

    private static List<Vec3d> spreadSamples() {
        // 三角分布的五个等概率区间中点，三个坐标轴独立采样。
        double[] quantiles = {Math.sqrt(0.2) - 1.0, Math.sqrt(0.6) - 1.0, 0.0,
                1.0 - Math.sqrt(0.6), 1.0 - Math.sqrt(0.2)};
        List<Vec3d> samples = new ArrayList<>();
        for (double x : quantiles) {
            for (double y : quantiles) {
                for (double z : quantiles) {
                    samples.add(new Vec3d(x, y, z).multiply(WIND_SPREAD));
                }
            }
        }
        return List.copyOf(samples);
    }

    private record Encounter(int flight, Vec3d from, Vec3d to, Box box) {
    }
}
