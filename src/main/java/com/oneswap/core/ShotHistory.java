package com.oneswap.core;

import com.oneswap.core.ProjectileForecast.Kind;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 关联近期瞄准和真实出手。按射手身份与弹种交接，不保留实体引用或向防御提供预测。 */
final class ShotHistory {
    static final ShotHistory INSTANCE = new ShotHistory();
    private static final int AIM_WINDOW = 2;
    private static final int DWELL_TICKS = 10;
    private static final int MOB_INTERVAL = 4;
    private static final Cone ENTER = Cone.of(10, 2);
    private static final Cone EXIT = Cone.of(12, 2.4);
    private final Map<UUID, Focus> focuses = new HashMap<>();
    private final Map<Key, Integer> fired = new HashMap<>();
    private final Map<Key, Aim> aimed = new HashMap<>();

    record Key(UUID uuid, int id, Kind kind, boolean player) {
        static Key of(LivingEntity actor, Kind kind) {
            return new Key(actor.getUuid(), actor.getId(), kind, actor instanceof PlayerEntity);
        }
    }

    private record Aim(Vec3d muzzle, Vec3d direction, int tick) {}

    private record Focus(Key key, RangedShot.Held held, int since, int tick) {
        boolean confirmed() { return tick - since >= DWELL_TICKS; }

        boolean follows(Key shooter, RangedShot.Held next, int now) {
            return key.equals(shooter) && now == tick + 1 && (next == null ? held == null : next.continues(held));
        }
    }

    /** 同时限制水平夹角与视线到目标中心的垂距。俯仰补偿不影响筛选。 */
    private record Cone(double sineSquared, double width) {
        static Cone of(double degrees, double width) {
            double sine = Math.sin(Math.toRadians(degrees));
            return new Cone(sine * sine, width);
        }

        boolean contains(float yaw, double dx, double dz) {
            double angle = Math.toRadians(yaw);
            double x = -Math.sin(angle), z = Math.cos(angle);
            double offset = Math.abs(z * dx - x * dz);
            return x * dx + z * dz > 0 && offset <= width + 1e-10
                    && offset * offset <= (dx * dx + dz * dz) * (sineSquared + 1e-12);
        }
    }

    boolean sampleMob(UUID uuid, int id, int tick) {
        return (tick + id) % MOB_INTERVAL == 0 || focuses.containsKey(uuid);
    }

    /** 候选须连续停留在进入范围内，确认后才放宽退出角。不同射手、弹种或蓄力不共享停留时间。 */
    boolean focused(Key key, RangedShot.Held held, int tick, float yaw, double dx, double dz) {
        var prior = focuses.get(key.uuid);
        boolean ongoing = prior != null && prior.follows(key, held, tick);
        var cone = ongoing && prior.confirmed() ? EXIT : ENTER;
        if (!cone.contains(yaw, dx, dz)) {
            focuses.remove(key.uuid);
            return false;
        }
        var focus = new Focus(key, held, ongoing ? prior.since : tick, tick);
        focuses.put(key.uuid, focus);
        return focus.confirmed();
    }

    void clear() {
        focuses.clear();
        fired.clear();
        aimed.clear();
    }

    void prune(int tick) {
        focuses.values().removeIf(f -> tick - f.tick > 1);
        fired.values().removeIf(last -> tick - last > 62);
        aimed.values().removeIf(a -> tick - a.tick > AIM_WINDOW);
    }

    void prepare(Key key, Vec3d muzzle, Vec3d velocity, int tick) {
        aimed.put(key, new Aim(muzzle, velocity.normalize(), tick));
    }

    boolean ready(Key key, int tick) {
        Integer last = fired.get(key);
        int elapsed = last == null ? Integer.MAX_VALUE : tick - last;
        return key.player ? elapsed > 2 : MobShot.nextShot(key.kind, elapsed);
    }

    boolean release(Key key, Vec3d origin, Vec3d velocity, int tick) {
        Integer last = fired.get(key);
        if (last != null && last >= tick) return false;
        // 生物可在同一准备动作内连射，单发间隔由 nextShot 约束。
        if (key.player) {
            var focus = focuses.get(key.uuid);
            if (focus != null && focus.key.equals(key)) focuses.remove(key.uuid);
        }
        fired.put(key, tick);
        Aim aim = aimed.remove(key);
        if (aim == null || tick < aim.tick || tick - aim.tick > AIM_WINDOW
                || origin.squaredDistanceTo(aim.muzzle) > 4) return false;
        // 容许生物射击的随机散度，玩家临时转向使用更窄的判定角。
        double angle = key.player ? 4 : key.kind == Kind.SMALL_FIREBALL ? 16 : 10;
        return aim.direction.dotProduct(velocity.normalize()) >= Math.cos(Math.toRadians(angle));
    }
}
