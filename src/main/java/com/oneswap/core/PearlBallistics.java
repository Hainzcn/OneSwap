package com.oneswap.core;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.function.IntFunction;

/** 1.21.11 空气中的逐刻弹道。解算只读位置与速度，投掷和 HUD 共用同一相遇条件。 */
final class PearlBallistics {
    static final double SPEED = 1.5;
    private static final double DRAG = 0.99F;
    private static final double GRAVITY = 0.03;
    private static final int MAX_FLIGHT = 40;
    private static final int MAX_DELAY = 24;
    private static final int MAX_AGE = 60;
    private static final double[] RADIAL_OFFSETS = {0, -0.6, 0.6, -1.2, 1.2, -1.8, 1.8, -2.4, 2.4};
    private static final double[] FRACTIONS = {0.6, 0.85, 0.35, 1, 0};
    private static final double[] SPREAD = {0, -0.01093, 0.01093};
    // 风弹边长 0.3125，箱底相对实体坐标下移 0.15。碰撞余量由发起检测的珍珠年龄决定。
    private static final Box WIND_BOX = new Box(-0.15625, -0.15, -0.15625, 0.15625, 0.1625, 0.15625);

    private PearlBallistics() {
    }

    record Shot(Vec3d eye, Vec3d carry) {
        Pearl launch(Vec3d direction) {
            return new Pearl(eye.add(0, -0.1, 0), direction.multiply(SPEED).add(carry), 0);
        }

        Vec3d windPosition(Vec3d direction, int ticks) {
            return eye.add(direction.multiply(SPEED).add(carry).multiply(ticks));
        }

    }

    record Target(IntFunction<Vec3d> path, double height) {
        Target(Vec3d feet, Vec3d velocity, double height) {
            this(t -> feet.add(velocity.x * t, velocity.y * Math.min(t, 4), velocity.z * t), height);
        }

        Vec3d after(int ticks) {
            return path.apply(ticks);
        }
    }

    record Pearl(Vec3d position, Vec3d velocity, int age) {
        Pearl next() {
            Vec3d next = velocity.add(0, -GRAVITY, 0).multiply(DRAG);
            return new Pearl(position.add(next), next, age + 1);
        }

        Pearl advance(int ticks) {
            Pearl current = this;
            for (int i = 0; i < ticks; i++) {
                current = current.next();
            }
            return current;
        }
    }

    record Intercept(Vec3d direction, Pearl state, int flightTicks, int hits) {
        Vec3d destination() {
            return state.position();
        }
    }

    record Launch(Vec3d direction, int delay, Intercept intercept) {
    }

    record Charge(int waitTicks, Shot shooter, Intercept intercept) {
        /** 珍珠线段仍穿过收缩箱的最大余量，换算为风弹单位方向的保守偏移。 */
        double tolerance() {
            Pearl state = intercept.state;
            var center = shooter.windPosition(intercept.direction, intercept.flightTicks);
            var box = collisionBox(state.age).offset(center);
            Vec3d end = state.next().position;
            double low = 0, high = box.getLengthX() * 0.5;
            for (int i = 0; i < 10; i++) {
                double radius = (low + high) / 2;
                if (box.contract(radius).raycast(state.position, end).isPresent()) low = radius;
                else high = radius;
            }
            return low / (SPEED * intercept.flightTicks);
        }
    }

    /** 实际散度可能使斜角交点提前。按距预定出手刻的差值选解，同差值优先较早者。 */
    record Window(int earliest, int preferred, int latest) {
        static Window diagonal(int remaining) {
            return new Window(Math.max(0, remaining - 2), Math.max(0, remaining), remaining + 6);
        }

        static Window vertical(int remaining) {
            return new Window(Math.max(0, remaining), Math.max(0, remaining), remaining + 6);
        }

        static Window manual() {
            return new Window(0, 0, 3);
        }

        Charge find(IntFunction<Shot> shots, Pearl pearl, Target target, boolean track) {
            Charge best = null;
            int difference = Integer.MAX_VALUE;
            for (int wait = 0; wait <= latest && pearl.age() < MAX_AGE; wait++) {
                int gap = Math.abs(wait - preferred);
                if (wait >= earliest && gap < difference) {
                    Shot shooter = shots.apply(wait);
                    Intercept hit = track ? intercept(shooter, pearl, target, wait) : straightUp(shooter, pearl);
                    if (hit != null) {
                        best = new Charge(wait, shooter, hit);
                        difference = gap;
                    }
                }
                if (wait >= preferred && wait - preferred + 1 >= difference) {
                    break;
                }
                pearl = pearl.next();
            }
            return best;
        }
    }

    private static Intercept straightUp(Shot shot, Pearl pearl) {
        Vec3d up = new Vec3d(0, 1, 0);
        int ticks = firstHit(pearl, shot, up, Math.min(MAX_FLIGHT, MAX_AGE - pearl.age()));
        return ticks <= 0 ? null : new Intercept(up, pearl.advance(ticks), ticks, 1);
    }

    /** 反解珍珠的水平初速，枚举整数相遇刻和出手间隔。偏差超过目标上方窗口则无解。 */
    static Launch plan(IntFunction<Shot> shots, Target target) {
        Shot shooter = shots.apply(0);
        Shot[] future = new Shot[MAX_DELAY + 1];
        future[0] = shooter;
        for (int i = 1; i < future.length; i++) {
            future[i] = shots.apply(i);
        }
        Launch best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        double scale = 0;
        double drag = 1;
        for (int age = 1; age <= MAX_AGE; age++) {
            drag *= DRAG;
            scale += drag;
            if (age < 5) {
                continue;
            }
            Vec3d feet = target.after(age);
            Vec3d delta = feet.subtract(shooter.eye());
            double distance = delta.horizontalLength();
            if (distance < 3 || distance > 75) {
                continue;
            }
            for (double radial : RADIAL_OFFSETS) {
                double ratio = (distance + radial) / (distance * scale);
                double vx = delta.x * ratio - shooter.carry().x;
                double vz = delta.z * ratio - shooter.carry().z;
                double vertical = SPEED * SPEED - vx * vx - vz * vz;
                if (vertical <= 0) {
                    continue;
                }
                Vec3d direction = new Vec3d(vx, Math.sqrt(vertical), vz).multiply(1 / SPEED);
                double drop = GRAVITY * DRAG * (age - scale) / (1 - DRAG);
                double height = -0.1 + (direction.y * SPEED + shooter.carry().y) * scale - drop - delta.y;
                if (height < 4 || height > 28) {
                    continue;
                }
                double cost = Math.abs(radial) + Math.abs(height - target.height()) * 0.23 + age * 0.012;
                if (cost >= bestCost) {
                    continue;
                }
                Pearl pearl = shooter.launch(direction).advance(age);
                for (int delay = Math.max(1, age - MAX_FLIGHT); delay <= Math.min(age - 1, MAX_DELAY); delay++) {
                    int flight = age - delay;
                    Intercept hit = encounter(future[delay], pearl, flight);
                    if (hit == null) {
                        continue;
                    }
                    double total = cost + (27 - hit.hits()) * 0.045 + flight * 0.01;
                    if (total < bestCost && firstHit(shooter.launch(direction).advance(delay),
                            future[delay], hit.direction(), flight) == flight) {
                        best = new Launch(direction, delay, hit);
                        bestCost = total;
                    }
                }
            }
        }
        return best;
    }

    /** 根据同步到的实际珍珠反解此刻出手的风弹，不能命中时返回 null。 */
    static Intercept intercept(Shot shot, Pearl pearl, Target target, int wait) {
        Pearl state = pearl;
        Intercept best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        for (int flight = 1; flight <= MAX_FLIGHT; flight++) {
            state = state.next();
            if (state.age() > MAX_AGE) {
                break;
            }
            double cost = flight * 0.025;
            if (target != null) {
                Vec3d offset = state.position().subtract(target.after(wait + flight));
                if (offset.y < 3 || offset.y > 30 || offset.horizontalLengthSquared() > 9) {
                    continue;
                }
                cost += offset.horizontalLength() + Math.abs(offset.y - target.height()) * 0.2;
            } else if (state.position().y < shot.eye().y + 1.5) {
                continue;
            }
            Intercept hit = encounter(shot, state, flight);
            if (hit == null) {
                continue;
            }
            double total = cost + (27 - hit.hits()) * 0.06;
            if (total < bestCost && firstHit(pearl, shot, hit.direction(), flight) == flight) {
                bestCost = total;
                best = hit;
            }
        }
        return best;
    }

    private static Intercept encounter(Shot shot, Pearl state, int flight) {
        Vec3d from = state.position();
        Vec3d to = state.next().position();
        Vec3d origin = shot.eye().add(shot.carry().multiply(flight));
        double radius = SPEED * flight;
        if (Math.abs(from.distanceTo(origin) - radius) > from.distanceTo(to) + 0.81) {
            return null;
        }
        Box box = collisionBox(state.age());
        Intercept best = null;
        for (double fraction : FRACTIONS) {
            Vec3d direction = from.lerp(to, fraction).subtract(origin).subtract(box.getCenter()).normalize();
            Vec3d center = origin.add(direction.multiply(radius));
            if (box.offset(center).raycast(from, to).isEmpty()) {
                continue;
            }
            int hits = sampleHits(box, center, flight, from, to);
            if (best == null || hits > best.hits()) {
                best = new Intercept(direction, state, flight, hits);
                if (hits == 27) {
                    break;
                }
            }
        }
        return best;
    }

    // 先生成的珍珠在本刻移动时检测上一刻的风弹箱。传送位置取珍珠该段的起点。
    static int firstHit(Pearl pearl, Shot shot, Vec3d direction, int limit) {
        for (int i = 0; i <= limit; i++) {
            Pearl next = pearl.next();
            Box box = collisionBox(pearl.age()).offset(shot.windPosition(direction, i));
            if (box.raycast(pearl.position(), next.position()).isPresent()) {
                return i;
            }
            pearl = next;
        }
        return -1;
    }

    private static Box collisionBox(int age) {
        return WIND_BOX.expand(Math.clamp((age - 2) / 20.0, 0, 0.3));
    }

    static int samples(Pearl state, Shot shooter, int flight, Vec3d direction) {
        return sampleHits(collisionBox(state.age()), shooter.windPosition(direction, flight),
                flight, state.position(), state.next().position());
    }

    private static int sampleHits(Box box, Vec3d center, int flight, Vec3d from, Vec3d to) {
        int hits = 0;
        for (double x : SPREAD) {
            for (double y : SPREAD) {
                for (double z : SPREAD) {
                    Vec3d drift = center.add(x * flight, y * flight, z * flight);
                    if (box.offset(drift).raycast(from, to).isPresent()) {
                        hits++;
                    }
                }
            }
        }
        return hits;
    }
}
