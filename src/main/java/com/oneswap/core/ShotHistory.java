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
    private static final double ENTER = cosineSquared(10);
    private static final double EXIT = cosineSquared(12);
    private final Map<Key, Draw> draws = new HashMap<>();
    private final Map<Key, Integer> fired = new HashMap<>();
    private final Map<Key, Aim> aimed = new HashMap<>();

    record Key(UUID uuid, int id, Kind kind, boolean player) {
        static Key of(LivingEntity actor, Kind kind) {
            return new Key(actor.getUuid(), actor.getId(), kind, actor instanceof PlayerEntity);
        }
    }

    enum PlayerAim { SKIP, PREVIEW, AIMED_BOW }

    private record Aim(Vec3d muzzle, Vec3d direction, int tick) {}
    private record Draw(RangedShot.Held held, int tick) {}

    private static double cosineSquared(double degrees) {
        double cosine = Math.cos(Math.toRadians(degrees));
        return cosine * cosine;
    }

    /** 仅连续拉动同一把弓时沿用退出角。俯仰和高度差不参与水平朝向判断。 */
    PlayerAim playerAim(Key key, RangedShot.Held held, int tick, float headYaw, double dx, double dz) {
        if (!ready(key, tick)) return PlayerAim.SKIP;
        if (held.weapon() != RangedShot.Weapon.BOW) return PlayerAim.PREVIEW;
        var prior = draws.get(key);
        boolean ongoing = prior != null && tick == prior.tick + 1 && held.continues(prior.held);
        double yaw = Math.toRadians(headYaw);
        double dot = dz * Math.cos(yaw) - dx * Math.sin(yaw);
        double threshold = ongoing ? EXIT : ENTER;
        if (dot > 0 && dot * dot >= (dx * dx + dz * dz) * (threshold - 1e-12)) {
            draws.put(key, new Draw(held, tick));
            return PlayerAim.AIMED_BOW;
        }
        draws.remove(key);
        return PlayerAim.SKIP;
    }

    void clear() {
        draws.clear();
        fired.clear();
        aimed.clear();
    }

    void prune(int tick) {
        draws.values().removeIf(d -> tick - d.tick > 1);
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
        draws.remove(key);
        fired.put(key, tick);
        Aim aim = aimed.remove(key);
        if (aim == null || tick < aim.tick || tick - aim.tick > AIM_WINDOW
                || origin.squaredDistanceTo(aim.muzzle) > 4) return false;
        // 容许生物射击的随机散度，玩家临时转向使用更窄的判定角。
        double angle = key.player ? 4 : key.kind == Kind.SMALL_FIREBALL ? 16 : 10;
        return aim.direction.dotProduct(velocity.normalize()) >= Math.cos(Math.toRadians(angle));
    }
}
