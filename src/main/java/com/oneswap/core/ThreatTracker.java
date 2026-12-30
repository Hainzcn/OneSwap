package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.mob.Angerable;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.passive.IronGolemEntity;
import net.minecraft.entity.passive.TameableEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 汇总附近怪物与近期敌对玩家状态，供武器选择策略判断是否处于围攻中。 */
final class ThreatTracker {
    private static final double CROWD_MAX_DROP = 32.0;
    private static final Map<UUID, Integer> PROVOKED = new HashMap<>();
    private static int now;

    private ThreatTracker() {
    }

    static void provoke(UUID id, int until) {
        PROVOKED.put(id, until);
    }

    static void tick(int tick, boolean enabled) {
        now = tick;
        if (!enabled) {
            PROVOKED.clear();
        } else if (now % 20 == 0) {
            PROVOKED.values().removeIf(until -> until <= now);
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

    static void reset() {
        PROVOKED.clear();
        now = 0;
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
            return trackPlayers && DamageLedger.INSTANCE.hostile(other.getUuid());
        }
        if (!(entity instanceof LivingEntity)) {
            return false;
        }
        if (entity instanceof Angerable || entity instanceof IronGolemEntity) {
            Integer until = PROVOKED.get(entity.getUuid());
            return until != null && until > now;
        }
        return false;
    }
}
