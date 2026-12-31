package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.ProjectileEntity;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 伤害包只标识可能的来源。只把一次血量差归给同一采样期内唯一可确认的攻击者。 */
public final class DamageLedger {
    static final DamageLedger INSTANCE = new DamageLedger();
    private static final int WINDOW_TICKS = 1200;
    private static final float DAMAGE_THRESHOLD = 5;
    private final Map<UUID, Suspect> players = new HashMap<>();
    private final Map<UUID, Integer> mobs = new HashMap<>();
    private int now;
    private float lastHealth = -1;
    private int pendingUntil = -1;
    private Source pending;

    record Source(UUID id, boolean player) {}

    static final class Suspect {
        private int windowStart = -1;
        private float damage;
        private int hostileUntil = Integer.MIN_VALUE;

        boolean hostile(int tick) {
            return tick < hostileUntil;
        }

        boolean expired(int tick) {
            return !hostile(tick) && (windowStart < 0 || tick - windowStart >= WINDOW_TICKS);
        }

        void record(int tick, float loss) {
            if (hostile(tick)) {
                hostileUntil = tick + WINDOW_TICKS;
                return;
            }
            if (expired(tick)) {
                windowStart = tick;
                damage = 0;
            }
            damage += loss;
            if (damage > DAMAGE_THRESHOLD) {
                hostileUntil = tick + WINDOW_TICKS;
                windowStart = -1;
            }
        }
    }

    public static void onClientTick(MinecraftClient mc) {
        var cfg = OneSwapConfig.get();
        var self = mc.player;
        if (self == null || !self.isAlive() || mc.world == null || !cfg.enabled) {
            reset();
            return;
        }
        if (mc.isPaused()) return;
        INSTANCE.sample(INSTANCE.now + 1, self.getHealth(), self.getAbsorptionAmount(), cfg.hostilePlayerTracking);
        ThreatTracker.tick(INSTANCE.now, cfg.crowdAwareness);
    }

    public static void reset() {
        INSTANCE.clear();
        ThreatTracker.reset();
    }

    public static void onDamagePacket(MinecraftClient mc, int victimId, int causeId) {
        var self = mc.player;
        var cfg = OneSwapConfig.get();
        if (self == null || !self.isAlive() || mc.world == null || !cfg.enabled) {
            return;
        }
        // 原版箭矢的 cause 是射手，direct 是箭。仅在 cause 本身为投掷物时再查询所有者。
        var source = causeId < 0 ? null : mc.world.getEntityById(causeId);
        if (source instanceof ProjectileEntity projectile) {
            source = projectile.getOwner();
        }
        if (victimId == self.getId()) {
            Source attacker = source instanceof LivingEntity && Targeting.opponent(self, source)
                    && (!(source instanceof PlayerEntity) || cfg.hostilePlayerTracking)
                    ? new Source(source.getUuid(), source instanceof PlayerEntity) : null;
            INSTANCE.accept(attacker);
        } else if (source == self && mc.world.getEntityById(victimId) instanceof LivingEntity victim) {
            if (cfg.hudActive() && Targeting.opponent(self, victim)) {
                AttackMemory.INSTANCE.damage(victim.getUuid(), self.age);
            }
            if (cfg.crowdAwareness) ThreatTracker.provoke(victim.getUuid(), INSTANCE.now + 1 + WINDOW_TICKS);
        }
    }

    void accept(Source source) {
        pending = pendingUntil <= now || source != null && source.equals(pending) ? source : null;
        pendingUntil = now + 2;
    }

    void sample(int tick, float health, float absorption, boolean trackPlayers) {
        now = tick;
        if (!trackPlayers) {
            players.clear();
            if (pending != null && pending.player) {
                pending = null;
            }
        }
        float total = health + absorption;
        if (total < lastHealth && pending != null && tick <= pendingUntil) {
            if (pending.player) {
                players.computeIfAbsent(pending.id, id -> new Suspect()).record(tick, lastHealth - total);
            } else {
                mobs.put(pending.id, tick + 100);
            }
        }
        if (total != lastHealth || tick >= pendingUntil) {
            pending = null;
            pendingUntil = -1;
        }
        lastHealth = total;
        if (tick % 20 == 0) {
            players.values().removeIf(entry -> entry.expired(tick));
            mobs.values().removeIf(until -> until <= tick);
        }
    }

    boolean hostile(UUID id) {
        Suspect suspect = players.get(id);
        return suspect != null && suspect.hostile(now);
    }

    boolean attackedBy(UUID id) {
        return mobs.getOrDefault(id, 0) > now;
    }

    void clear() {
        players.clear();
        mobs.clear();
        pending = null;
        pendingUntil = -1;
        lastHealth = -1;
        now = 0;
    }
}
