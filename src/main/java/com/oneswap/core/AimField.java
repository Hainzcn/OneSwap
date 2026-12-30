package com.oneswap.core;

import com.oneswap.core.AimModel.Mode;
import net.minecraft.util.math.Vec3d;

import java.util.Arrays;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import static com.oneswap.core.AimModel.mass;

/** 在垂直于发射方向的平面上估计命中收益。网格坐标以中心为原点，右、上为正。 */
public final class AimField {
    public static final int SIZE = 65;
    private static final int MID = SIZE / 2;
    private static final int CELLS = 5;
    private final Vec3d axis;
    private final Vec3d right;
    private final Vec3d up;
    private final double halfX;
    private final double halfY;
    private final float[] scores = new float[SIZE * SIZE];
    private int occluded;

    private AimField(Vec3d axis, double halfX, double halfY) {
        this.axis = axis;
        this.right = AimModel.rightOf(axis);
        this.up = right.crossProduct(axis).normalize();
        this.halfX = halfX;
        this.halfY = halfY;
    }

    public boolean compatible(AimField old) {
        return old != null && occluded == old.occluded && right.dotProduct(old.right) > 0.9;
    }

    public Vec3d axis() { return axis; }
    public Vec3d rightEdge() { return axis.add(right.multiply(halfX)); }
    public Vec3d topEdge() { return axis.add(up.multiply(halfY)); }
    public float score(int x, int y) { return scores[y * SIZE + x]; }

    private Vec3d direction(int x, int y) {
        return axis.add(right.multiply((x - MID) * halfX / MID))
                .add(up.multiply((y - MID) * halfY / MID)).normalize();
    }

    static AimField compute(RangedShot shot, AimModel model, ArrowBallistics.Solution hit,
                            boolean blocking, BiPredicate<Vec3d, Vec3d> clear) {
        var arrow = shot.projectile();
        double width = model.width(), height = model.height(), sx = model.sx(), sy = model.sy();
        var modes = model.modes();
        double rx = width + 2.6 * sx, ry = height + 2.6 * sy;
        for (Mode mode : modes) {
            if (mode.weight() > 0.03) {
                rx = Math.max(rx, Math.min(6 * width + 4 * sx, Math.abs(mode.x()) + width + sx));
                ry = Math.max(ry, Math.min(6 * height + 4 * sy, Math.abs(mode.y()) + height + sy));
            }
        }
        var field = new AimField(model.axis(), rx / model.reach(), ry / model.reach());
        field.accumulate(modes, width, height, sx, sy, rx, ry);
        field.weight(shot, hit, blocking);
        field.mask(direction -> arrow.clear(new ArrowBallistics.Solution(direction, hit.ticks()), clear));
        return field;
    }

    static AimField wind(PearlBallistics.Charge charge,
                         BiPredicate<Vec3d, Vec3d> clear) {
        int flight = charge.intercept().flightTicks();
        var shooter = charge.shooter();
        var state = charge.intercept().state();
        double radius = Math.min(0.45, (0.85 + flight * 0.012) / (PearlBallistics.SPEED * flight));
        AimField field = new AimField(charge.intercept().direction(), radius, radius);
        // 同一相遇刻使用 17 × 17 个方向，每个方向沿用风弹求解器的 27 个散度样本。
        for (int y = 0; y < SIZE; y += 4) {
            for (int x = 0; x < SIZE; x += 4) {
                Vec3d direction = field.direction(x, y);
                field.scores[y * SIZE + x] = PearlBallistics.samples(state, shooter, flight, direction) / 27F;
            }
        }
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                int x0 = x / 4 * 4, x1 = Math.min(x0 + 4, SIZE - 1);
                int y0 = y / 4 * 4, y1 = Math.min(y0 + 4, SIZE - 1);
                float dx = (x - x0) / 4F, dy = (y - y0) / 4F;
                float low = field.score(x0, y0) * (1 - dx) + field.score(x1, y0) * dx;
                float high = field.score(x0, y1) * (1 - dx) + field.score(x1, y1) * dx;
                field.scores[y * SIZE + x] = low * (1 - dy) + high * dy;
            }
        }
        field.mask(direction -> clear.test(shooter.eye(), shooter.windPosition(direction, flight)));
        return field;
    }

    private void accumulate(List<Mode> modes, double width, double height, double sx, double sy, double rx, double ry) {
        double[] horizontal = new double[SIZE];
        for (Mode mode : modes) {
            for (int x = 0; x < SIZE; x++) {
                horizontal[x] = mass((x - MID) * rx / MID - mode.x(), width, sx);
            }
            for (int y = 0; y < SIZE; y++) {
                double row = mode.weight() * mass((y - MID) * ry / MID - mode.y(), height, sy);
                for (int x = 0; x < SIZE; x++) {
                    scores[y * SIZE + x] += (float) (row * horizontal[x]);
                }
            }
        }
    }

    private void weight(RangedShot shot, ArrowBallistics.Solution hit, boolean blocking) {
        ArrowBallistics arrow = shot.projectile();
        Vec3d velocity = arrow.impactVelocity(hit);
        double launch = arrow.impactSpeed(hit.ticks());
        Vec3d drift = velocity.subtract(axis.multiply(launch));
        double full = shot.damage(shot.weapon() == RangedShot.Weapon.CROSSBOW ? 3.15 : 3);
        double speedSq = drift.lengthSquared() + launch * launch;
        double along = drift.dotProduct(axis), across = drift.dotProduct(right), vertical = drift.dotProduct(up);
        for (int y = 0; y < SIZE; y++) {
            double v = (y - MID) * halfY / MID;
            for (int x = 0; x < SIZE; x++) {
                int i = y * SIZE + x;
                double chance = scores[i];
                if (chance < 0.001) {
                    scores[i] = 0;
                    continue;
                }
                double u = (x - MID) * halfX / MID;
                double dot = (along + u * across + v * vertical) / Math.sqrt(1 + u * u + v * v);
                double speed = Math.sqrt(Math.max(0, speedSq + 2 * launch * dot));
                double damage = Math.min(1, shot.damage(speed) / full);
                scores[i] *= (float) ((1 - chance * 0.7 * (1 - damage)) * (blocking ? 0.2 : 1));
            }
        }
    }

    /** 各分区沿本区收益峰值检测遮挡，受阻时清空整个分区。 */
    private void mask(Predicate<Vec3d> clear) {
        for (int y = 0; y < CELLS; y++) {
            for (int x = 0; x < CELLS; x++) {
                int x0 = x * SIZE / CELLS, x1 = (x + 1) * SIZE / CELLS;
                int y0 = y * SIZE / CELLS, y1 = (y + 1) * SIZE / CELLS;
                int peak = strongest(x0, y0, x1, y1);
                if (scores[peak] > 0 && !clear.test(direction(peak % SIZE, peak / SIZE))) {
                    occluded |= 1 << (y * CELLS + x);
                    for (int row = y0; row < y1; row++) {
                        Arrays.fill(scores, row * SIZE + x0, row * SIZE + x1, 0);
                    }
                }
            }
        }
    }

    private int strongest(int x0, int y0, int x1, int y1) {
        int index = y0 * SIZE + x0;
        int distance = Integer.MAX_VALUE;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int i = y * SIZE + x;
                int d = (x - MID) * (x - MID) + (y - MID) * (y - MID);
                if (scores[i] > scores[index] || scores[i] == scores[index] && d < distance) {
                    index = i;
                    distance = d;
                }
            }
        }
        return index;
    }
}
