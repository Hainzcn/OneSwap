package com.oneswap.core;

import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.ThreatAwareness.Charge;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** 关联近期瞄准和真实出手。按射手身份与弹种交接，不保留实体引用或向防御提供预测。 */
final class ShotHistory {
    static final ShotHistory INSTANCE = new ShotHistory();
    private static final int AIM_WINDOW = 2;
    private static final int PLAYER_DWELL = 10;
    private static final int MOB_DWELL = 2;
    private static final int MOB_INTERVAL = 4;
    private static final Cone ENTER = Cone.of(10, 2);
    private static final Cone EXIT = Cone.of(12, 2.4);
    private final Map<UUID, Focus> focuses = new HashMap<>();
    private final Map<Key, Volley> fired = new HashMap<>();
    private final Map<UUID, Release> observed = new HashMap<>();
    private final Map<Key, Aim> aimed = new HashMap<>();

    record Key(UUID uuid, int id, Kind kind, boolean player) {
        boolean continuous() {
            return !player && (kind == Kind.SMALL_FIREBALL || kind == Kind.TRIDENT);
        }

        static Key of(LivingEntity actor, Kind kind) {
            return new Key(actor.getUuid(), actor.getId(), kind, actor instanceof PlayerEntity);
        }
    }

    record Release(Key owner, UUID volley, int tick, boolean matched) {}
    private record Volley(UUID first, int tick, Aim aim) {}
    private record Aim(Vec3d muzzle, Vec3d direction, int tick) {}

    private record Focus(Key key, RangedShot.Held held, boolean loaded, int since, int tick, int shots, int lastShot) {
        boolean confirmed() { return tick - since >= (key.player ? PLAYER_DWELL : MOB_DWELL); }

        boolean follows(Key shooter, RangedShot.Held next, boolean charged, int now) {
            if (!key.equals(shooter) || now != tick + 1) return false;
            if (next == null) return held == null;
            if (charged) return held != null && next.weapon() == held.weapon() && next.hand() == held.hand();
            return !loaded && next.continues(held);
        }

        Focus release(int when) {
            return new Focus(key, held, loaded, since, tick, shots + 1, when);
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

    boolean focused(Key key, RangedShot.Held held, int tick, float yaw, double dx, double dz) {
        return track(key, held, false, tick, yaw, dx, dz) != null;
    }

    Charge observeMob(Key key, MobShot.Action action, int tick, float yaw, double dx, double dz) {
        if (!key.continuous() && !ready(key, tick)) return null;
        var focus = track(key, action.held(), action.loaded(), tick, yaw, dx, dz);
        if (focus == null) return null;
        return action.charge(tick, focus.since, focus.shots, focus.lastShot);
    }

    /** 候选须连续停留在进入范围内，确认后才放宽退出角。装填完成与上弦属于同一轮。 */
    private Focus track(Key key, RangedShot.Held held, boolean loaded, int tick, float yaw, double dx, double dz) {
        var prior = focuses.get(key.uuid);
        boolean ongoing = prior != null && prior.follows(key, held, loaded, tick);
        var cone = ongoing && prior.confirmed() ? EXIT : ENTER;
        if (!cone.contains(yaw, dx, dz)) {
            focuses.remove(key.uuid);
            return null;
        }
        var focus = ongoing ? new Focus(key, held, loaded, prior.since, tick, prior.shots, prior.lastShot)
                : new Focus(key, held, loaded, tick, tick, 0, 0);
        focuses.put(key.uuid, focus);
        return focus.confirmed() ? focus : null;
    }

    boolean begin(int tick, boolean sense, boolean previews, Predicate<Key> present) {
        if (!sense && !previews) {
            clear();
            return false;
        }
        if (!sense) aimed.clear();
        observed.values().removeIf(r -> tick - r.tick > 3);
        focuses.values().removeIf(f -> tick - f.tick > 1 || !present.test(f.key));
        fired.entrySet().removeIf(e -> tick - e.getValue().tick > 62 || !present.test(e.getKey()));
        aimed.entrySet().removeIf(e -> tick - e.getValue().tick > AIM_WINDOW || !present.test(e.getKey()));
        return true;
    }

    void forget(UUID uuid) {
        focuses.remove(uuid);
        fired.keySet().removeIf(key -> key.uuid.equals(uuid));
        aimed.keySet().removeIf(key -> key.uuid.equals(uuid));
    }

    void clear() {
        focuses.clear();
        fired.clear();
        observed.clear();
        aimed.clear();
    }

    void prepare(Key key, Vec3d muzzle, Vec3d velocity, int tick) {
        aimed.put(key, new Aim(muzzle, velocity.normalize(), tick));
    }

    Release recent(UUID projectile) {
        return observed.get(projectile);
    }

    boolean ready(Key key, int tick) {
        var last = fired.get(key);
        int elapsed = last == null ? Integer.MAX_VALUE : tick - last.tick;
        return key.player ? elapsed > 2 : MobShot.nextShot(key.kind, elapsed);
    }

    /** 齐射共享一次动作交接。每支箭独立核对瞄准证据，加载和扫描只接收首次观测。 */
    Release release(Key key, UUID projectile, Vec3d origin, Vec3d velocity, int tick) {
        if (observed.containsKey(projectile)) return null;
        var volley = fired.get(key);
        if (volley != null && volley.tick > tick) return null;
        if (volley == null || volley.tick < tick) {
            var focus = focuses.get(key.uuid);
            if (focus != null && focus.key.equals(key)) {
                if (key.continuous()) focuses.put(key.uuid, focus.release(tick));
                else focuses.remove(key.uuid);
            }
            volley = new Volley(projectile, tick, aimed.remove(key));
            fired.put(key, volley);
        }
        var aim = volley.aim;
        double angle = key.player ? 4 : key.kind == Kind.SMALL_FIREBALL ? 16 : 10;
        boolean matched = aim != null && tick >= aim.tick && tick - aim.tick <= AIM_WINDOW
                && origin.squaredDistanceTo(aim.muzzle) <= 4
                && aim.direction.dotProduct(velocity.normalize()) >= Math.cos(Math.toRadians(angle));
        var release = new Release(key, volley.first, tick, matched);
        observed.put(projectile, release);
        return release;
    }
}
