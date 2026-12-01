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
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 威胁账本：这个玩家此刻是不是「身处怪群」。
 *
 * <p>两条互不相干的数据通道，在这里汇成一个布尔值（见 {@link #isCrowded}）：</p>
 *
 * <ul>
 *   <li><b>附近的怪</b>：以玩家为中心扫一个盒子，数里面的 {@link Monster}，
 *       以及「被我打过、现在带着怒气」的中立生物。纯本地查询，不依赖任何同步包。</li>
 *   <li><b>敌对的玩家</b>：靠原版本来就有的 {@code EntityDamageS2CPacket} 反推。
 *       这个包由 {@code ServerWorld#sendEntityDamage} 用 {@code sendToNearbyPlayers} 广播，
 *       带 {@code entityId} 与 {@code sourceCauseId}，我们能知道「谁打了谁」，
 *       但<b>没有伤害数值</b>——数值只能用本地血量差补（见 {@link #sampleDamage}）。</li>
 * </ul>
 *
 * <p>为什么要自己记账而不是问实体：{@code LivingEntity#lastDamageSource} 在 1.21.11 是
 * private 且没有 getter；{@code MobEntity#getTarget()}、{@code Angerable#getAngryAt()}、
 * {@code LivingEntity#getAttacker()} 读的都是不联网的普通字段，客户端恒为空。
 * 所以「它有仇恨」「它盯着谁」这类问题在客户端根本答不了，只能从伤害包这条旁路推。</p>
 *
 * <p>所有状态都只活在本进程里，不发包、不写盘、不碰服务端。总开关关掉时连账本都不留，
 * 已攒的状态会当场清空，不会在后台继续积累。</p>
 */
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
    /** 队列上限：暂停菜单里长时间不收包时兜底，丢弃而不是无限增长。 */
    private static final int PACKET_QUEUE_LIMIT = 256;

    /**
     * 伤害包的中转队列。
     *
     * <p>包的处理入口在 {@code ClientPlayNetworkHandler#onEntityDamage} 的 HEAD，这时候
     * 还没走 {@code NetworkThreadUtils.forceMainThread}，可能仍在网络线程上；碰世界会出事。
     * 所以这里只塞两个 int（包进一个 long），真正的解析放到主线程的 tick 里做。</p>
     */
    private static final ConcurrentLinkedQueue<Long> PACKETS = new ConcurrentLinkedQueue<>();
    /** 敌对玩家账本：UUID → 累计窗口与敌对到期时间。 */
    private static final Map<UUID, Suspect> SUSPECTS = new HashMap<>();
    /** 被我打过的中立生物：实体 id → 期满 tick。 */
    private static final Map<Integer, Integer> PROVOKED = new HashMap<>();

    /** 自己的 tick 时钟。不用 {@code player.age}：重生会换成新实体，age 会倒退。 */
    private static int now;
    /** 账本变化的版本号，给选锤缓存当键的一部分。 */
    private static int version;
    private static int pruneTimer;

    /** 上一 tick 的血量（含伤害吸收）；负值表示还没取过基线。 */
    private static float lastHealth = -1.0F;
    /** 这一 tick 的伤害该记给谁；由伤害包填，由血量差分消费。 */
    private static UUID pendingAttacker;
    private static int pendingTick = Integer.MIN_VALUE;
    /** 上一 tick 的玩家实例，用来在重生/换世界时重置基线。 */
    private static ClientPlayerEntity lastPlayer;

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

    /**
     * 收到一个伤害包。只读两个 int，任何线程调都安全。
     *
     * @param victimId 被打的实体 id
     * @param causeId  造成伤害的实体 id（箭这类间接伤害给的是射手），没有则为 -1
     */
    public static void onDamagePacket(int victimId, int causeId) {
        if (PACKETS.size() >= PACKET_QUEUE_LIMIT) {
            PACKETS.clear();
        }
        PACKETS.add(((long) victimId << 32) | (causeId & 0xFFFFFFFFL));
    }

    /** 每个客户端 tick 末尾调用：收包、算血量差、清过期项。 */
    public static void onClientTick(MinecraftClient mc) {
        ClientPlayerEntity player = mc == null ? null : mc.player;
        if (player == null || mc.world == null) {
            reset();
            return;
        }
        if (player != lastPlayer) {
            // 重生、换维度、重新进服：基线归零，别拿上个身体的血量做差
            lastPlayer = player;
            lastHealth = -1.0F;
            pendingAttacker = null;
        }

        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.crowdAwareness) {
            // 总开关关掉：账本一并清空，不留后台状态
            if (!SUSPECTS.isEmpty() || !PROVOKED.isEmpty() || !PACKETS.isEmpty()) {
                reset();
            }
            lastHealth = player.getHealth() + player.getAbsorptionAmount();
            return;
        }

        now++;
        drainPackets(mc, player);
        sampleDamage(player, cfg);
        if (++pruneTimer >= TICK_RATE) {
            pruneTimer = 0;
            prune();
        }
    }

    /** 账本版本号。敌对状态一变就跳号，用来作废选锤缓存。 */
    public static int stateVersion() {
        return version;
    }

    /**
     * 玩家此刻算不算「身处怪群」。
     *
     * <p>只数盒子里的实体，不遍历世界：{@code getOtherEntities} 走的是实体分区索引，
     * 8 格半径大约只碰到两三个 section。调用点在选锤里，而选锤本身按 tick 缓存，
     * 所以实战频率是「一次攻击最多一次」——也就是<b>打的那一刻才判</b>，不是预先存档的口径。</p>
     *
     * <p>盒子不是正方体：水平各扩 {@code crowdRadius}，<b>竖直方向只往下多扩当前跌距</b>
     * （见 {@link #downwardReach}）。人悬在半空时怪都在脚下十几格，正方盒子看不见它们，
     * 于是「正砸进一群怪里」这件事要等到落地、挨打才被发现——那已经晚了。</p>
     */
    public static boolean isCrowded(PlayerEntity player) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.crowdAwareness || player == null) {
            return false;
        }
        double radius = cfg.crowdRadius > 0.0 ? cfg.crowdRadius : 8.0;
        int threshold = Math.max(1, cfg.crowdThreshold);
        World world = player.getEntityWorld();
        if (world == null) {
            return false;
        }
        Box bounds = player.getBoundingBox();
        double down = downwardReach(player, radius);
        Box box = new Box(
                bounds.minX - radius, bounds.minY - down, bounds.minZ - radius,
                bounds.maxX + radius, bounds.maxY + radius, bounds.maxZ + radius);
        return world.getOtherEntities(player, box, e -> isThreat(e, player)).size() >= threshold;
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

    /** 这个玩家此前有没有在窗口内打掉我足够的血。默认关闭（见 {@code hostilePlayerTracking}）。 */
    public static boolean isHostilePlayer(UUID id) {
        if (id == null || !OneSwapConfig.get().hostilePlayerTracking) {
            return false;
        }
        Suspect suspect = SUSPECTS.get(id);
        return suspect != null && suspect.hostileUntil > now;
    }

    /** 断线、换世界时清空。 */
    public static void reset() {
        PACKETS.clear();
        SUSPECTS.clear();
        PROVOKED.clear();
        lastHealth = -1.0F;
        pendingAttacker = null;
        pendingTick = Integer.MIN_VALUE;
        lastPlayer = null;
        now = 0;
        pruneTimer = 0;
        version++;
    }

    // ── 内部实现 ────────────────────────────────────────────────

    /**
     * 把中转队列里的包落到账本上。
     *
     * <ul>
     *   <li>被打的是我、来源是别的玩家 → 记下待归属的攻击者。</li>
     *   <li>来源是我、被打的是别人 → 记下「我刚才打了它」，中立生物据此算作威胁。</li>
     * </ul>
     */
    private static void drainPackets(MinecraftClient mc, ClientPlayerEntity player) {
        Long packed;
        while ((packed = PACKETS.poll()) != null) {
            long value = packed;
            int victimId = (int) (value >>> 32);
            int causeId = (int) value;
            Entity source = mc.world == null ? null : mc.world.getEntityById(causeId);
            if (victimId == player.getId()) {
                if (source instanceof PlayerEntity attacker && attacker != player) {
                    pendingAttacker = attacker.getUuid();
                    pendingTick = now;
                }
            } else if (source == player) {
                PROVOKED.put(victimId, now + ANGER_TICKS);
            }
        }
    }

    /**
     * 用本地血量差补上伤害包缺失的数值。
     *
     * <p>血量走 {@code HealthUpdateS2CPacket} → {@code ClientPlayerEntity#updateHealth}，与伤害包
     * 在同一次服务端结算里发出，落到同一个客户端 tick。所以「这一 tick 掉了多少」可以直接记给
     * 这一 tick 记下的攻击者。</p>
     *
     * <p>口径是<b>实际掉血</b>（含伤害吸收）：护甲、韧性、抗性、保护全都会让这个数小于原始伤害。
     * 这是玩家口中的「打掉我多少血」，代价是高防御目标要挨更多下才够阈值。掉血为正（回血、
     * 重生）时直接跳过。</p>
     */
    private static void sampleDamage(ClientPlayerEntity player, OneSwapConfig cfg) {
        float current = player.getHealth() + player.getAbsorptionAmount();
        if (lastHealth < 0.0F) {
            lastHealth = current;
            return;
        }
        float loss = lastHealth - current;
        lastHealth = current;
        if (loss <= 0.0F) {
            return;
        }
        // 允许跨一 tick：血量包偶尔比伤害包晚到一帧
        if (pendingAttacker == null || now - pendingTick > 1) {
            pendingAttacker = null;
            return;
        }
        if (cfg.hostilePlayerTracking) {
            applyDamage(pendingAttacker, loss);
        }
        pendingAttacker = null;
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
            version++;
        }
    }

    /**
     * 这个实体此时此刻算不算威胁。
     *
     * <p>中立生物的怒气客户端读不到（{@code Angerable} 的字段不联网），所以只能反着推：
     * <b>我打过它，就假设它现在冲着我来</b>。铁傀儡不实现 {@link Angerable} 但一样会还手，
     * 单独列出来。自家驯服的宠物用 {@code OWNER_UUID}（tracked data，客户端可读）排除。</p>
     */
    private static boolean isThreat(Entity entity, PlayerEntity player) {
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
            return isHostilePlayer(other.getUuid());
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
        boolean changed = SUSPECTS.entrySet().removeIf(entry -> {
            Suspect suspect = entry.getValue();
            return suspect.hostileUntil <= now
                    && (suspect.windowStart < 0 || now - suspect.windowStart > WINDOW_TICKS);
        });
        PROVOKED.entrySet().removeIf(entry -> entry.getValue() <= now);
        if (changed) {
            version++;
        }
    }
}
