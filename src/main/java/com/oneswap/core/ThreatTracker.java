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
    /** 原版逻辑 tick 频率，用来把「一分钟」换算成 tick。 */
    private static final int TICK_RATE = 20;
    /** 累计窗口 / 敌对窗口长度：一分钟。 */
    private static final int WINDOW_TICKS = 60 * TICK_RATE;
    /** 窗口内累计打掉超过这么多血，就判为敌对玩家（严格大于，所以 5.0 不算）。 */
    private static final float DAMAGE_THRESHOLD = 5.0F;
    /** 「被我打过」的中立生物按威胁看待的时长；大多怒气持续 40–60 秒，取满一分钟。 */
    private static final int ANGER_TICKS = 60 * TICK_RATE;
    /** 群怪判定往下最多看多少格（见 {@link #downwardReach}）。 */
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
    /** 上一 tick 的玩家实例，用来在重生/换世界时重置基线。 */
    private static ClientPlayerEntity lastPlayer;
    private static World lastWorld;

    private ThreatTracker() {
    }

    /** 由一个敌方玩家造成的伤害账目。 */
    private static final class Suspect {
        /** 本轮累计窗口的起点；-1 表示还没开窗。 */
        int windowStart = -1;
        /** 窗口内累计被打掉的血量。 */
        float damage;
        /** 敌对到期的 tick，小于等于 {@link #now} 表示不敌对。 */
        int hostileUntil = Integer.MIN_VALUE;
    }

    // ── 外部入口 ────────────────────────────────────────────────

    /** 原版在客户端线程处理完伤害包后调用一次。 */
    public static void onDamagePacket(MinecraftClient mc, int victimId, int causeId) {
        ClientPlayerEntity player = mc.player;
        World world = mc.world;
        updateContext(player, world);
        OneSwapConfig cfg = OneSwapConfig.get();
        if (player == null || world == null || !cfg.crowdAwareness) {
            return;
        }
        Entity source = world.getEntityById(causeId);
        int sampleTick = now + 1;
        if (victimId == player.getId()) {
            if (cfg.hostilePlayerTracking) {
                boolean unambiguous = pendingDamage == null || sampleTick - pendingDamage.tick() > 1;
                UUID attacker = unambiguous && source instanceof PlayerEntity other && other != player
                        ? other.getUuid() : null;
                pendingDamage = new DamageSample(attacker, sampleTick);
            }
        } else if (source == player) {
            PROVOKED.put(victimId, sampleTick + ANGER_TICKS);
        }
    }

    public static void onClientTick(MinecraftClient mc) {
        ClientPlayerEntity player = mc.player;
        updateContext(player, mc.world);
        if (player == null || mc.world == null) {
            return;
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.crowdAwareness) {
            SUSPECTS.clear();
            PROVOKED.clear();
        }

        now++;
        if (!cfg.crowdAwareness || !cfg.hostilePlayerTracking
                || (pendingDamage != null && now - pendingDamage.tick() > 1)) {
            pendingDamage = null;
        }
        sampleDamage(player);
        if (++pruneTimer >= TICK_RATE) {
            pruneTimer = 0;
            prune();
        }
    }

    private static void updateContext(ClientPlayerEntity player, World world) {
        if (world != lastWorld) {
            reset();
            lastWorld = world;
        }
        if (player != lastPlayer) {
            lastPlayer = player;
            lastHealth = -1.0F;
            pendingDamage = null;
        }
    }

    /**
     * 玩家此刻算不算「身处怪群」。
     *
     * <p>只数盒子里的实体，不遍历世界：{@code getOtherEntities} 走的是实体分区索引，
     * 选锤时才查询一次，判定反映攻击当下玩家周围的实体。</p>
     *
     * <p>盒子不是正方体：水平各扩 {@code crowdRadius}，<b>竖直方向只往下多扩当前跌距</b>
     * （见 {@link #downwardReach}）。人悬在半空时怪都在脚下十几格，正方盒子看不见它们，
     * 于是「正砸进一群怪里」这件事要等到落地、挨打才被发现——那已经晚了。</p>
     */
    static boolean isCrowded(PlayerEntity player, OneSwapConfig cfg) {
        if (!cfg.crowdAwareness) {
            return false;
        }
        double radius = cfg.crowdRadius;
        World world = player.getEntityWorld();
        if (world == null) {
            return false;
        }
        Box bounds = player.getBoundingBox();
        double down = downwardReach(player, radius);
        Box box = new Box(
                bounds.minX - radius, bounds.minY - down, bounds.minZ - radius,
                bounds.maxX + radius, bounds.maxY + radius, bounds.maxZ + radius);
        return world.getOtherEntities(player, box, e -> isThreat(e, player, cfg.hostilePlayerTracking)).size() >= cfg.crowdThreshold;
    }

    /**
     * 竖直方向往下看多远：半径 + 当前跌距。
     *
     * <p>跌距正好是「还有多少格落地」（{@link Entity#fallDistance} 由原版在移动时维护、落地归零），
     * 把它加进来，判的就从「身边有没有怪」变成「<b>落点周围有没有怪</b>」——高空下落时
     * 脚下一群僵尸也能提前算成群怪，风爆锤才会在砸下去之前就换到手上。</p>
     *
     * <p>上限 {@link #CROWD_MAX_DROP}：从两百格自由落体时没必要为一个还不知道在哪的怪群预留续航，
     * 盒子也总得有个头，否则 {@code getOtherEntities} 会顺着竖直方向扫过一整列 section。</p>
     */
    private static double downwardReach(PlayerEntity player, double radius) {
        double drop = player.fallDistance;
        // NaN / 负值（上升中、刚起跳）一律按「不往下多看」处理
        if (!(drop > 0.0)) {
            return radius;
        }
        return radius + Math.min(drop, CROWD_MAX_DROP);
    }

    /** 断线、换世界时清空。 */
    public static void reset() {
        SUSPECTS.clear();
        PROVOKED.clear();
        lastHealth = -1.0F;
        pendingDamage = null;
        lastPlayer = null;
        lastWorld = null;
        now = 0;
        pruneTimer = 0;
    }

    // ── 内部实现 ────────────────────────────────────────────────

    /** 血量差只能在单一来源的样本中归因。保留一 tick 等待血量同步。 */
    private static void sampleDamage(ClientPlayerEntity player) {
        float current = player.getHealth() + player.getAbsorptionAmount();
        if (lastHealth >= 0.0F && current < lastHealth && pendingDamage != null) {
            if (pendingDamage.attacker() != null) {
                applyDamage(pendingDamage.attacker(), lastHealth - current);
            }
            pendingDamage = null;
        } else if (lastHealth < 0.0F || current > lastHealth) {
            pendingDamage = null;
        }
        lastHealth = current;
    }

    /**
     * 记一笔「某玩家打掉我多少血」，并按窗口规则升级成敌对。
     *
     * <p>规则：第一次挨打开一分钟的累计窗口；窗口内累计超过 5 点立刻转敌对，敌对同样维持一分钟；
     * 敌对期间再挨这个人的打，窗口直接续一分钟。</p>
     */
    private static void applyDamage(UUID id, float loss) {
        Suspect suspect = SUSPECTS.computeIfAbsent(id, key -> new Suspect());
        if (suspect.hostileUntil > now) {
            suspect.hostileUntil = now + WINDOW_TICKS;
            return;
        }
        if (suspect.windowStart < 0 || now - suspect.windowStart > WINDOW_TICKS) {
            suspect.windowStart = now;
            suspect.damage = 0.0F;
        }
        suspect.damage += loss;
        if (suspect.damage > DAMAGE_THRESHOLD) {
            suspect.hostileUntil = now + WINDOW_TICKS;
            suspect.windowStart = -1;
            suspect.damage = 0.0F;
        }
    }

    /**
     * 这个实体此时此刻算不算威胁。
     *
     * <p>中立生物的怒气客户端读不到（{@code Angerable} 的字段不联网），所以只能反着推：
     * <b>我打过它，就假设它现在冲着我来</b>。铁傀儡不实现 {@link Angerable} 但一样会还手，
     * 单独列出来。自家驯服的宠物用 {@code OWNER_UUID}（tracked data，客户端可读）排除。</p>
     */
    private static boolean isThreat(Entity entity, PlayerEntity player, boolean trackPlayers) {
        if (entity == player || !entity.isAlive()) {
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
            return suspect != null && suspect.hostileUntil > now;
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
        SUSPECTS.entrySet().removeIf(entry -> {
            Suspect suspect = entry.getValue();
            return suspect.hostileUntil <= now
                    && (suspect.windowStart < 0 || now - suspect.windowStart > WINDOW_TICKS);
        });
        PROVOKED.entrySet().removeIf(entry -> entry.getValue() <= now);
    }
}
