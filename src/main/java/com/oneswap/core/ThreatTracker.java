package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.Angerable;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.passive.IronGolemEntity;
import net.minecraft.entity.passive.TameableEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 汇总附近怪物与近期敌对玩家状态，供武器选择策略判断是否处于围攻中。 */
public final class ThreatTracker {
    private static final int TICK_RATE = 20;
    private static final int WINDOW_TICKS = 60 * TICK_RATE;
    private static final float DAMAGE_THRESHOLD = 5.0F;
    private static final double CROWD_MAX_DROP = 32.0;

    private record DamageSample(UUID attacker, int tick) {
    }

    /** 敌对玩家账本：UUID → 累计窗口与敌对到期时间。 */
    private static final Map<UUID, Suspect> SUSPECTS = new HashMap<>();
    /** 被我打过的中立生物：实体 id → 期满 tick。 */
    private static final Map<Integer, Integer> PROVOKED = new HashMap<>();

    /** 自己的 tick 时钟。不用 {@code player.age}：重生会换成新实体，age 会倒退。 */
    private static int now;
    private static int pruneTimer;

    /** 上一 tick 的血量（含伤害吸收）；负值表示还没取过基线。 */
    private static float lastHealth = -1.0F;
    private static DamageSample pendingDamage;

    private ThreatTracker() {
    }

    static final class Suspect {
        private int windowStart = -1;
        private float damage;
        private int hostileUntil = Integer.MIN_VALUE;

        boolean hostile(int tick) {
            return tick < hostileUntil;
        }

        boolean expired(int tick) {
            return !hostile(tick) && (windowStart < 0 || tick - windowStart > WINDOW_TICKS);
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

    /** 原版在客户端线程处理完伤害包后调用一次。 */
    public static void onDamagePacket(MinecraftClient mc, int victimId, int causeId) {
        ClientPlayerEntity player = mc.player;
        World world = mc.world;
        OneSwapConfig cfg = OneSwapConfig.get();
        if (player == null || world == null || !cfg.enabled || !cfg.crowdAwareness) {
            return;
        }
        Entity source = world.getEntityById(causeId);
        int sampleTick = now + 1;
        if (victimId == player.getId()) {
            if (cfg.hostilePlayerTracking) {
                // 同一 tick 内到达多个伤害包时无法归因到单一来源，记为未知攻击者
                boolean isolated = pendingDamage == null || sampleTick - pendingDamage.tick() > 1;
                UUID attacker = isolated && source instanceof PlayerEntity other && Targeting.opponent(player, other)
                        ? other.getUuid() : null;
                pendingDamage = new DamageSample(attacker, sampleTick);
            }
        } else if (source == player) {
            PROVOKED.put(victimId, sampleTick + WINDOW_TICKS);
        }
    }

    public static void onClientTick(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        OneSwapConfig cfg = OneSwapConfig.get();
        if (player == null || mc.world == null || !cfg.enabled || !cfg.crowdAwareness) {
            reset();
            return;
        }
        now++;
        if (!cfg.hostilePlayerTracking) {
            clearDamage();
        } else {
            if (pendingDamage != null && now - pendingDamage.tick() > 1) {
                pendingDamage = null;
            }
            sampleDamage(player);
        }
        if (++pruneTimer >= TICK_RATE) {
            pruneTimer = 0;
            prune();
        }
    }

    /** 检索范围按已累积的跌距向下扩展，至多额外检查 32 格。 */
    static boolean isCrowded(PlayerEntity player, OneSwapConfig cfg) {
        if (!cfg.crowdAwareness) {
            return false;
        }
        double radius = cfg.crowdRadius;
        Box bounds = player.getBoundingBox();
        double down = downwardReach(player, radius);
        Box box = new Box(
                bounds.minX - radius, bounds.minY - down, bounds.minZ - radius,
                bounds.maxX + radius, bounds.maxY + radius, bounds.maxZ + radius);
        return player.getEntityWorld()
                .getOtherEntities(player, box, e -> isThreat(e, player, cfg.hostilePlayerTracking))
                .size() >= cfg.crowdThreshold;
    }

    private static double downwardReach(PlayerEntity player, double radius) {
        double drop = player.fallDistance;
        // NaN / 负值（上升中、刚起跳）一律按「不往下多看」处理
        if (!(drop > 0.0)) {
            return radius;
        }
        return radius + Math.min(drop, CROWD_MAX_DROP);
    }

    public static void reset() {
        clearDamage();
        PROVOKED.clear();
        now = 0;
        pruneTimer = 0;
    }

    private static void clearDamage() {
        SUSPECTS.clear();
        lastHealth = -1.0F;
        pendingDamage = null;
    }

    /** 血量差只能在单一来源的样本中归因。保留一 tick 等待血量同步。 */
    private static void sampleDamage(ClientPlayerEntity player) {
        float current = player.getHealth() + player.getAbsorptionAmount();
        if (lastHealth >= 0.0F && current < lastHealth && pendingDamage != null) {
            if (pendingDamage.attacker() != null) {
                SUSPECTS.computeIfAbsent(pendingDamage.attacker(), key -> new Suspect()).record(now, lastHealth - current);
            }
            pendingDamage = null;
        } else if (lastHealth < 0.0F || current > lastHealth) {
            pendingDamage = null;
        }
        lastHealth = current;
    }

    /** 中立生物的怒气未同步到客户端，以近期被本地玩家攻击过作为近似条件。 */
    private static boolean isThreat(Entity entity, PlayerEntity player, boolean trackPlayers) {
        if (!Targeting.opponent(player, entity)) {
            return false;
        }
        if (entity instanceof TameableEntity tame && tame.isOwner(player)) {
            return false;
        }
        if (entity instanceof Monster) {
            return true;
        }
        if (entity instanceof PlayerEntity other) {
            Suspect suspect = trackPlayers ? SUSPECTS.get(other.getUuid()) : null;
            return suspect != null && suspect.hostile(now);
        }
        if (!(entity instanceof LivingEntity)) {
            return false;
        }
        if (entity instanceof Angerable || entity instanceof IronGolemEntity) {
            Integer until = PROVOKED.get(entity.getId());
            return until != null && until > now;
        }
        return false;
    }

    /** 清掉过期的账目。每 20 tick 一次，两张表都很小。 */
    private static void prune() {
        SUSPECTS.values().removeIf(suspect -> suspect.expired(now));
        PROVOKED.entrySet().removeIf(entry -> entry.getValue() <= now);
    }
}
