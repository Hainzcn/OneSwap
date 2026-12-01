package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.AttributeModifiersComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.math.MathHelper;

import java.util.Map;

/**
 * 武器识别与快捷栏搜索。
 *
 * <p>识别统一走物品标签（{@link ItemTags#SWORDS} / {@link ItemTags#AXES}）加 {@link Items#MACE} 直判，
 * 这样不会被模组武器的额外属性干扰，也不需要解析 AttributeModifier。</p>
 */
public final class WeaponScanner {
    public static final int HOTBAR_SIZE = 9;

    // ── 选锤结果的单格缓存 ───────────────────────────────────────
    /**
     * 上一次 {@link #findMaceForSwap} 的输入快照与结果。
     *
     * <p>同一次攻击里 {@code macePreempts}（左键）与 {@code onPreAttack}（attackEntity）会连着问两遍，
     * 滑翔烟花、自动点击之类的外力还可能让左键在极短时间内反复进来。评分本身是 36 格的线性扫描，
     * 绝对值很小，但没必要在同一 tick 里重复做——用「玩家 + 年龄（tick 计数）+ 两个开关 + 目标指纹」
     * 当键，命中就直接返回，物品被真的挪动时由 {@link #invalidateMaceCache()} 立刻作废。</p>
     *
     * <p>目标指纹必须进键：评分现在要看目标的护甲与血量，同一个 tick 里换了目标（或目标掉血）
     * 结论就可能不同，只按玩家缓存会读到上一次的答案。</p>
     */
    private static PlayerEntity cachePlayer;
    private static int cacheAge = Integer.MIN_VALUE;
    private static boolean cachePreferHotbar;
    private static boolean cacheAllowInventory;
    private static int cacheTargetId = Integer.MIN_VALUE;
    private static MaceTarget cacheTarget = MaceTarget.NONE;
    /** 威胁账本的版本号。同一个 tick 里敌对玩家变了（刚挨了一刀），结论就得重算。 */
    private static int cacheThreatVersion = Integer.MIN_VALUE;
    private static int cachePick = -1;

    private WeaponScanner() {
    }

    public static WeaponKind kindOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return WeaponKind.OTHER;
        }
        if (stack.isOf(Items.MACE)) {
            return WeaponKind.MACE;
        }
        if (stack.isIn(ItemTags.SPEARS)) {
            return WeaponKind.SPEAR;
        }
        if (stack.isIn(ItemTags.SWORDS)) {
            return WeaponKind.SWORD;
        }
        if (stack.isIn(ItemTags.AXES)) {
            return WeaponKind.AXE;
        }
        return WeaponKind.OTHER;
    }

    /**
     * 按配置挑出这一次秒切该用哪一把锤，返回 {@link PlayerInventory} 索引：0-8 表示快捷栏里的那把
     * （只换选中格，不动物品），9-35 表示主背包里的那把（要真实换上来）。没有可用目标返回 -1。
     *
     * <p>两种模式：</p>
     * <ul>
     *   <li><b>优先快捷栏</b>（{@code preferHotbar = true}）：先只在 0-8 里挑，挑到就用，主背包不参与
     *       比较；挑不到且 {@code allowInventory} 为真时，才去 9-35 里挑。{@code allowInventory}
     *       为假时直接返回 -1，也就是「快捷栏没锤就不切」。</li>
     *   <li><b>全局择优</b>（{@code preferHotbar = false}）：0-35 一趟扫完，取最高分。同分时取槽号小的，
     *       而快捷栏的槽号天然更小，所以「一样好时优先快捷栏」是免费的，不需要额外加权。
     *       {@code allowInventory} 为假时把扫描范围收回到 0-8，等价于优先快捷栏模式。</li>
     * </ul>
     *
     * <p><b>滑翔中恒返回 -1</b>：原版砸击要求 {@code !isGliding()}，滑翔时跌距再怎么涨也砸不出暴击，
     * 切过去只是白换一趟手（见 {@link MaceState#GLIDING}）。</p>
     *
     * <p>结果按「玩家 + 年龄（tick 计数）+ 两个开关 + 目标指纹」缓存一格：同一次攻击里
     * {@code macePreempts} 与 {@code onPreAttack} 会连着问两遍，同一 tick 内不会重复扫背包。
     * 物品被真的挪动时由 {@link #invalidateMaceCache()} 立刻作废。</p>
     *
     * @param preferHotbar   是否只先看快捷栏（见 {@link OneSwapConfig#preferHotbarMace}）
     * @param allowInventory 是否允许把主背包里的锤换上来（见 {@link OneSwapConfig#inventoryMaceSwap}）
     * @param target         这一下要打的目标；只用来读护甲与血量，不产生任何副作用，可以为 null
     */
    public static int findMaceForSwap(PlayerEntity player, PlayerInventory inventory,
                                      boolean preferHotbar, boolean allowInventory, Entity target) {
        if (inventory == null) {
            return -1;
        }
        int age = player == null ? -1 : player.age;
        int targetId = target == null ? -1 : target.getId();
        MaceTarget info = MaceTarget.of(target);
        int threatVersion = ThreatTracker.stateVersion();
        if (player == cachePlayer && age == cacheAge && targetId == cacheTargetId
                && preferHotbar == cachePreferHotbar && allowInventory == cacheAllowInventory
                && threatVersion == cacheThreatVersion
                && info.equals(cacheTarget)) {
            return cachePick;
        }
        int pick = computeMaceForSwap(player, inventory, preferHotbar, allowInventory, info);
        cachePlayer = player;
        cacheAge = age;
        cachePreferHotbar = preferHotbar;
        cacheAllowInventory = allowInventory;
        cacheTargetId = targetId;
        cacheTarget = info;
        cacheThreatVersion = threatVersion;
        cachePick = pick;
        return pick;
    }

    private static int computeMaceForSwap(PlayerEntity player, PlayerInventory inventory,
                                          boolean preferHotbar, boolean allowInventory, MaceTarget target) {
        MaceState state = maceState(player);
        // 滑翔中打不出砸击，换过去只是白换手
        if (state == MaceState.GLIDING) {
            return -1;
        }
        double fall = player.fallDistance;
        float base = baseAttackDamage(player);
        // 群怪判定只在这里问一次：整个选锤过程共用同一个答案，不会每把锤都去扫一遍周围
        boolean crowded = ThreatTracker.isCrowded(player);
        // 群怪 + 正在下落：能脱身的那把（风爆锤）才是这一发该用的，它可能不在快捷栏里。
        // 这时候「快捷栏优先」必须让位——快捷栏里那把致密锤在怪群里救不了场（见 maceTier）。
        // 仍然尊重 inventoryMaceSwap：不允许动背包时就只用快捷栏里有的
        if (crowded && isSmashState(state) && allowInventory && !isWindMace(inventory,
                bestMace(inventory, 0, HOTBAR_SIZE, state, fall, base, target, crowded))) {
            int wind = bestMace(inventory, HOTBAR_SIZE, PlayerInventory.MAIN_SIZE, state, fall, base, target, crowded);
            if (isWindMace(inventory, wind)) {
                return wind;
            }
        }
        if (preferHotbar) {
            int hotbar = bestMace(inventory, 0, HOTBAR_SIZE, state, fall, base, target, crowded);
            if (hotbar >= 0 || !allowInventory) {
                return hotbar;
            }
            return bestMace(inventory, HOTBAR_SIZE, PlayerInventory.MAIN_SIZE, state, fall, base, target, crowded);
        }
        int end = allowInventory ? PlayerInventory.MAIN_SIZE : HOTBAR_SIZE;
        return bestMace(inventory, 0, end, state, fall, base, target, crowded);
    }

    /** 这一格是带风爆的锤吗——群怪档的唯一入场券（见 {@link #maceTier}）。 */
    private static boolean isWindMace(PlayerInventory inventory, int slot) {
        if (inventory == null || slot < 0) {
            return false;
        }
        ItemStack stack = inventory.getStack(slot);
        return stack.isOf(Items.MACE) && level(stack, Enchantments.WIND_BURST) > 0;
    }

    /** 丢弃上一次的选锤结果。物品被挪动之后必须调用，否则同一 tick 内会读到旧答案。 */
    public static void invalidateMaceCache() {
        cachePlayer = null;
        cacheAge = Integer.MIN_VALUE;
        cacheTargetId = Integer.MIN_VALUE;
        cacheTarget = MaceTarget.NONE;
        cachePick = -1;
    }

    /**
     * 在 {@code [from, to)} 区间里挑最优的锤，同分取槽号最小的那把。
     *
     * <p>比较的是三元组 {@code (档次, 这一发的期望伤害, 槽号)}，从主到次：</p>
     * <ol>
     *   <li><b>档次</b>：3 = 身处怪群、正在下落（低空高空都算）且有风爆（放弃收人头，先保住滞空）；
     *       2 = 这一下就能打死目标；1 = 打不死，但正在低空下落且这把有风爆（留着弹起来打下一发）；
     *       0 = 其余。见 {@link #maceTier}。</li>
     *   <li><b>期望伤害</b>：按目标护甲、自身攻击力、跌距算出来的真实伤害，见 {@link #expectedDamage}。</li>
     *   <li><b>槽号</b>：用严格大于比较，并列时先遇到的那把留在结果里；区间按槽号升序扫，
     *       于是「同分取最左」是免费的，区间从 0 开始时也自带「快捷栏优先」。</li>
     * </ol>
     */
    private static int bestMace(PlayerInventory inventory, int from, int to,
                                MaceState state, double fall, float base, MaceTarget target, boolean crowded) {
        int bestSlot = -1;
        int bestTier = -1;
        float bestDamage = -1.0F;
        for (int slot = from; slot < to; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !stack.isOf(Items.MACE)) {
                continue;
            }
            float damage = expectedDamage(stack, state, fall, base, target);
            int tier = maceTier(stack, state, target, damage, crowded);
            if (tier > bestTier || (tier == bestTier && damage > bestDamage)) {
                bestTier = tier;
                bestDamage = damage;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    /**
     * 在快捷栏里挑一把长矛。
     *
     * <p>只按突进（{@link Enchantments#LUNGE}）等级打分：伤害和攻速在秒切时取的是
     * 旧武器（空手）的属性，唯一真正生效的就是长矛的突进附魔。等级相同取最左边一把。</p>
     */
    public static int findSpearSlot(PlayerEntity player, PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        int bestSlot = -1;
        int bestScore = -1;

        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !stack.isIn(ItemTags.SPEARS)) {
                continue;
            }
            int score = spearScore(stack);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    /**
     * 在主背包（不含快捷栏）里挑一把长矛，返回 {@link PlayerInventory} 索引，找不到返回 -1。
     *
     * <p>索引区间与 {@link #findMaceForSwap} 一致：0-8 是快捷栏，9..MAIN_SIZE 是主背包。
     * 打分规则也与快捷栏那把相同（突进等级优先），保证「背包路径」选出来的矛和
     * 「快捷栏路径」会选的是同一把。</p>
     */
    public static int findSpearInInventory(PlayerEntity player, PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        int bestSlot = -1;
        int bestScore = -1;

        for (int slot = HOTBAR_SIZE; slot < PlayerInventory.MAIN_SIZE; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (stack.isEmpty() || !stack.isIn(ItemTags.SPEARS)) {
                continue;
            }
            int score = spearScore(stack);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    /** 长矛打分：只有突进附魔真正影响前刺结算，等级相同取更靠前的一把。 */
    private static int spearScore(ItemStack stack) {
        return level(stack, Enchantments.LUNGE) * 10;
    }

    /**
     * 重锤的四种状态，决定评分该看哪几项。
     *
     * <p>划分依据是「这一发能不能砸出暴击」以及「砸出来以后谁在贡献伤害」：</p>
     * <ul>
     *   <li>{@link #GROUND}：砸击不成立，密度与风爆都是废的，只有破甲还对带甲目标有意义。</li>
     *   <li>{@link #FALLING}：砸击成立但跌距不大，密度按跌距放大的总量还没起来，
     *       这时风爆的「把玩家弹回空中」比这一发多打的那点血更值——弹起来之后下一发才轮到密度锤。</li>
     *   <li>{@link #HIGH_FALL}：跌距够大，密度是线性乘上去的，这一发的主要伤害来源就是它。</li>
     *   <li>{@link #GLIDING}：原版砸击要求 {@code !isFallFlying()}，滑翔时跌距再大也砸不出暴击，直接不切。</li>
     * </ul>
     */
    public enum MaceState {
        GROUND,
        FALLING,
        HIGH_FALL,
        GLIDING
    }

    /**
     * 判断玩家当前处于哪一档重锤状态。
     *
     * <p>状态只读原版字段，不额外记任何东西：{@code Entity#fallDistance}（1.21.5 起是 double）
     * 由原版在移动时维护，落地/骑乘/传送时归零，客户端这一份就是本地预测值——
     * 秒切要在发攻击包之前做决定，读它就够了。</p>
     */
    public static MaceState maceState(PlayerEntity player) {
        if (player == null) {
            return MaceState.GROUND;
        }
        // 滑翔中跌距照样在涨，但原版砸击要求玩家不是滑翔状态
        if (player.isGliding()) {
            return MaceState.GLIDING;
        }
        if (player.isOnGround() || player.hasVehicle() || player.isTouchingWater()) {
            return MaceState.GROUND;
        }
        double fall = player.fallDistance;
        // 原版是严格大于：MaceItem#shouldDealAdditionalDamage 写的是 fallDistance > 1.5。
        // 恰好等于阈值那一瞬间切过去，落下去是打不出砸击的。
        if (fall <= fallThreshold()) {
            return MaceState.GROUND;
        }
        return fall >= highFallThreshold() ? MaceState.HIGH_FALL : MaceState.FALLING;
    }

    /** 砸击成立所需的最小跌距；配置里填 0 或负数时退回 1.5。 */
    private static double fallThreshold() {
        double value = OneSwapConfig.get().fallThreshold;
        return value > 0 ? value : 1.5;
    }

    /** 判定「跌距够大，密度开始压过连击」的高度；配得比上面的阈值还低时收敛成阈值本身。 */
    private static double highFallThreshold() {
        double value = OneSwapConfig.get().highFallThreshold;
        double low = fallThreshold();
        return value > low ? value : low;
    }

    private static final int TIER_PLAIN = 0;
    private static final int TIER_CHAIN = 1;
    private static final int TIER_KILL = 2;
    private static final int TIER_CROWD = 3;

    /**
     * 这一把锤在这一次攻击里的「档次」——只回答策略问题，不回答伤害问题。
     *
     * <ul>
     *   <li>{@link #TIER_CROWD}：身处怪群（{@link ThreatTracker#isCrowded}）、这一发能砸出暴击
     *       （{@link MaceState#FALLING} 与 {@link MaceState#HIGH_FALL} 都算）、且这把带风爆。
     *       这时候收掉眼前这一只并不解围：落地之后还有别的怪在等你，所以风爆的滞空价值压过
     *       致死档——把玩家弹回空中，近战怪那 1–2 秒够不到人，下一发密度锤的起步跌距也更高。
     *       整个档次里只有这一条会<b>主动放弃</b>一次击杀。</li>
     *   <li>{@link #TIER_KILL}：这一发的期望伤害已经够打死目标（含伤害吸收），那就不必考虑下一发，
     *       直接比伤害。这一档就是「打不死才谈连击」的分界。</li>
     *   <li>{@link #TIER_CHAIN}：打不死，但正处在低空下落（{@link MaceState#FALLING}）且这把带风爆。
     *       低空时砸击基础加成有每格 4.0 且密度基数还小，把玩家弹回高空让下一发致密锤上场，
     *       整轮期望高于这一发多打的那几点。周围没有怪群时它才轮得到——有怪群时上面那档已经接管。</li>
     *   <li>{@link #TIER_PLAIN}：其余情况，交给期望伤害排序。</li>
     * </ul>
     *
     * <p>为什么不把风爆折成一个伤害值：那需要一个「风爆能把玩家弹多高」的常数，
     * 而这个值随击退抗性、是否贴墙、是否在水中全变，硬编码只会得到一套只在特定场景下才碰巧对的手感。
     * 致死判定则完全由血量决定，没有可调的魔法数。</p>
     *
     * <p>注意 {@link #TIER_CROWD} 与目标的血量无关：哪怕这一发能打死，只要身边还有别的怪，
     * 也仍然优先续命。只有当周围干净（{@code crowded} 为假）时，才回到单体最优。</p>
     *
     * <p><b>高空也算</b>：以前这一档只认低空（{@link MaceState#FALLING}），理由是「高空这一发
     * 正是密度锤的收益峰值」。但只要下面还有一群怪，落地就是被围——从高空砸死一只再落进人堆，
     * 换来的只是一次击杀和接下来的围殴。按「能不能脱身」先活着，比这一发多打的那点伤害要紧，
     * 所以判据放宽到「能砸出暴击即可」，不看高度。代价是被反复弹起时伤害几乎为零，
     * 这一点由玩家的出手时机决定，档位不替玩家做这个取舍。</p>
     */
    private static int maceTier(ItemStack stack, MaceState state, MaceTarget target, float damage, boolean crowded) {
        boolean hasWind = level(stack, Enchantments.WIND_BURST) > 0;
        if (crowded && isSmashState(state) && hasWind) {
            return TIER_CROWD;
        }
        if (target.lethal(damage)) {
            return TIER_KILL;
        }
        if (state == MaceState.FALLING && hasWind) {
            return TIER_CHAIN;
        }
        return TIER_PLAIN;
    }

    /** 能砸出重锤暴击的两档下落（地面砸不出、滑翔砸不出，见 {@link #maceState}）。 */
    private static boolean isSmashState(MaceState state) {
        return state == MaceState.FALLING || state == MaceState.HIGH_FALL;
    }

    /**
     * 这一把锤打下去、经过目标护甲之后实际会掉多少血。
     *
     * <p>公式全部来自 1.21.11 的原版实现（逐条对着字节码核过），这里只做「换成候选武器」这一件事：</p>
     * <ul>
     *   <li>砸击基础加成（{@code MaceItem#getBonusAttackDamage}）：跌距 ≤3 时每格 4.0；
     *       3–8 每格 2.0（{@code 12 + 2×(f−3)}）；8 以上每格 1.0（{@code 22 + (f−8)}）。
     *       它有拐点，这正是「多高才算高空」不能凭感觉设的原因。</li>
     *   <li>致密：每级每格 +0.5（{@code density.json} 的 linear base 0.5 / per_level 0.5）。</li>
     *   <li>护甲减伤（{@code DamageUtil#getDamageLeft}）：
     *       {@code g = clamp(armor − raw/(2+tough/4), 0.2×armor, 20)}，{@code h = g/25}。</li>
     *   <li>破甲：直接减护甲有效性 {@code h − 0.15×级}（{@code breach.json} 用的是 add 效果，
     *       {@code AddEnchantmentEffect} 就是 {@code value + amount}，加性而非乘性），结果夹到 [0,1]。</li>
     * </ul>
     *
     * <p>客户端调不了 {@code DamageUtil#getDamageLeft} 的完整版：它只在 {@code world instanceof
     * ServerWorld} 时才去查武器的护甲有效性附魔，客户端那一支会把破甲整段跳过。所以这里把这五行
     * 照抄过来并把破甲补上，顺带省掉构造 DamageSource。</p>
     *
     * <p>目标没有护甲时减伤为 0，直接返回 raw。目标不是生物时 {@link MaceTarget#NONE} 的护甲是 0，
     * 排序退化成「谁 raw 高选谁」。</p>
     */
    private static float expectedDamage(ItemStack stack, MaceState state, double fall,
                                        float base, MaceTarget target) {
        boolean smash = state == MaceState.FALLING || state == MaceState.HIGH_FALL;
        float raw = base;
        if (smash) {
            raw += smashBonus(fall) + 0.5F * level(stack, Enchantments.DENSITY) * (float) fall;
        }
        float armor = target.armor();
        if (armor <= 0.0F) {
            return raw;
        }
        float toughness = target.toughness();
        float reduction = MathHelper.clamp(armor - raw / (2.0F + toughness / 4.0F), armor * 0.2F, 20.0F);
        float effectiveness = reduction / 25.0F - 0.15F * level(stack, Enchantments.BREACH);
        return raw * (1.0F - MathHelper.clamp(effectiveness, 0.0F, 1.0F));
    }

    /** 原版砸击基础加成：分段线性，拐点在 3 格与 8 格。 */
    private static float smashBonus(double fall) {
        if (fall <= 3.0) {
            return (float) (4.0 * fall);
        }
        if (fall <= 8.0) {
            return (float) (12.0 + 2.0 * (fall - 3.0));
        }
        return (float) (22.0 + (fall - 8.0));
    }

    /**
     * 秒切瞬间自身的攻击力。
     *
     * <p>取属性值而不是物品上的修饰符：攻击力受力量效果、模组武器底子等影响，全都体现在
     * {@code ATTACK_DAMAGE} 上。比较的是「几把锤之间谁更好」，而几把锤的底子完全一样
     * （本模组的路子是让锤继承剑/斧的底子，锤自身的 attack_damage 不生效），所以这个近似只影响
     * 破甲那一项的绝对值，不影响排序方向。</p>
     */
    private static float baseAttackDamage(PlayerEntity player) {
        double value = player.getAttributeValue(EntityAttributes.ATTACK_DAMAGE);
        return value > 1.0 ? (float) value : 1.0F;
    }

    /**
     * 攻击目标身上与重锤结算有关的那几个数。
     *
     * <p>前三个（护甲、韧性、血量含伤害吸收）决定「过甲后打多少」，{@link #reduction} 决定
     * 「过甲之后还要再打几折」——抗性提升与保护附魔（也就是「等效生命」的换算系数）。</p>
     *
     * <p>全是原版公开 API，客户端这一份是准的：</p>
     * <ul>
     *   <li>血量走 {@code DataTracker}（{@code LivingEntity#getHealth()} 读的就是 tracked data），
     *       原版对所有生物同步；状态效果由 {@code EntityStatusEffectS2CPacket} 同步。</li>
     *   <li>护甲是 {@code floor(getAttributeValue(ARMOR))}，属性由 {@code EntityTrackerEntry} 发
     *       {@code EntityAttributesS2CPacket} 同步，装备变化时客户端本地还会重算一次。</li>
     * </ul>
     *
     * <p>不需要玉（Jade）之类的信息模组：它显示的护甲就是同一句 {@code getArmor()}，
     * 血量就是同一句 {@code getHealth()}，没有独占数据。抗性和保护它也不显示。</p>
     */
    public record MaceTarget(float armor, float toughness, float health, float reduction) {
        /** 目标不是生物（或没有目标）：无护甲、不减伤、打不死。 */
        public static final MaceTarget NONE = new MaceTarget(0.0F, 0.0F, Float.POSITIVE_INFINITY, 1.0F);

        /** 会挂保护附魔的槽位。原版 {@code enchantable/armor} 覆盖到狼铠/马铠，所以带上 BODY。 */
        private static final EquipmentSlot[] ARMOR_SLOTS = {
                EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.BODY
        };

        public static MaceTarget of(Entity entity) {
            if (!(entity instanceof LivingEntity living)) {
                return NONE;
            }
            return new MaceTarget(
                    living.getArmor(),
                    (float) living.getAttributeValue(EntityAttributes.ARMOR_TOUGHNESS),
                    living.getHealth() + living.getAbsorptionAmount(),
                    reductionOf(living));
        }

        /**
         * 过甲之后的伤害还要乘多少——抗性提升 × 保护附魔。
         *
         * <p>抗性提升（{@code LivingEntity#modifyAppliedDamage}）：
         * {@code i = (amplifier + 1) × 5}，{@code amount × max(25 − i, 0) / 25}。
         * 也就是 I 级减 20%、II 级 40%、III 级 60%、IV 级 80%、V 级直接归零。
         * 这条是整段结算里唯一「客户端能读到输入、但代码里没算」的项——血量和护甲都在，
         * 唯独效果等级之前没读，于是抗性 IV 的目标会被当成满血纸人。</p>
         *
         * <p>保护附魔（{@code EnchantmentHelper#getProtectionAmount} + {@code DamageUtil#getInflictedDamage}）：
         * 每级 1 点，四点相加后夹到 20，{@code amount × (1 − points/25)}。
         * 原版那个方法要 {@code ServerWorld}，客户端这一支直接返回 0，所以这里按附魔等级自己加。
         * 只用 {@code Enchantments.PROTECTION}：火焰/弹射/爆炸保护对玩家近战不生效。</p>
         */
        private static float reductionOf(LivingEntity living) {
            float factor = 1.0F;
            StatusEffectInstance resistance = living.getStatusEffect(StatusEffects.RESISTANCE);
            if (resistance != null) {
                int cut = (resistance.getAmplifier() + 1) * 5;
                factor *= Math.max(25 - cut, 0) / 25.0F;
            }
            if (factor <= 0.0F) {
                return 0.0F;
            }
            int points = 0;
            for (EquipmentSlot slot : ARMOR_SLOTS) {
                points += level(living.getEquippedStack(slot), Enchantments.PROTECTION);
            }
            factor *= 1.0F - MathHelper.clamp((float) points, 0.0F, 20.0F) / 25.0F;
            return Math.max(factor, 0.0F);
        }

        /**
         * 这一点伤害（已经过甲）够不够把目标打死。
         *
         * <p>伤害吸收算在 {@link #health} 里，减伤系数折进 {@link #effectiveHealth()}。</p>
         */
        public boolean lethal(float damage) {
            return damage >= effectiveHealth();
        }

        /** 等效生命：把抗性与保护折回血量，等价于「还要打多少过甲伤害才算打死」。 */
        public float effectiveHealth() {
            return reduction > 0.0F ? health / reduction : Float.POSITIVE_INFINITY;
        }
    }

    /**
     * 是否处于可打出重锤暴击的下落状态。
     *
     * <p>等价于 {@code maceState} 的两档下落；滑翔、水里、骑乘、站地面都算「不在下落」。
     * 刻意不判断竖直速度——跳跃顶点那一瞬速度可能为 0，加了会漏判。</p>
     */
    public static boolean isFalling(PlayerEntity player) {
        MaceState state = maceState(player);
        return state == MaceState.FALLING || state == MaceState.HIGH_FALL;
    }

    /**
     * 拿在手上与空手等价吗——既不给攻速也不给伤害。
     *
     * <p>判定不看物品类别，而是直接看它有没有 {@code attack_speed} / {@code attack_damage}
     * 这两个修饰符。这比列举「工具标签」更准：原版与模组的镐/铲/锄/剑/斧/三叉戟都会挂这两条，
     * 方块、食物、药水、木棍都不挂。</p>
     *
     * <p>木棍单独排除：它确实没有修饰符，但玩家攥着木棍多半是在建造，被抢成占位物会碍事，
     * 而且它随时可能被右键拿去搭方块。</p>
     */
    public static boolean isPlaceholder(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        if (kindOf(stack) != WeaponKind.OTHER) {
            return false;
        }
        if (stack.isOf(Items.STICK)) {
            return false;
        }
        return !hasCombatModifiers(stack);
    }

    /** 物品是否挂了攻速/伤害修饰符（工具、武器都有，方块与食物没有）。 */
    private static boolean hasCombatModifiers(ItemStack stack) {
        AttributeModifiersComponent modifiers = stack.get(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if (modifiers == null || modifiers.modifiers().isEmpty()) {
            return false;
        }
        EntityAttribute attackSpeed = EntityAttributes.ATTACK_SPEED.value();
        EntityAttribute attackDamage = EntityAttributes.ATTACK_DAMAGE.value();
        for (AttributeModifiersComponent.Entry entry : modifiers.modifiers()) {
            EntityAttribute attribute = entry.attribute().value();
            if (attribute == attackSpeed || attribute == attackDamage) {
                return true;
            }
        }
        return false;
    }

    /**
     * 在快捷栏里找一格可以「暂时腾空主手」的槽位：空槽优先，其次中性物品。
     *
     * <p>中性物品见 {@link #isPlaceholder}：不带攻速/伤害修饰符的东西，{@code ATTACK_SPEED}
     * 与空手一样是基础值 4.0、{@code ATTACK_DAMAGE} 一样是 1.0，拿来当占位物与空手等价。
     * 工具（镐/铲/锄等）自带攻速修饰符，会被排除——否则手持斧按右键会跳到镐上，
     * 突进就跟着镐的攻速走。</p>
     *
     * <p>两者都按「离原武器格最近」挑：选中框只跳一格，视觉上最不突兀。</p>
     *
     * @param exclude 要排除的格（原武器所在格）
     * @return 槽位序号；找不到返回 -1
     */
    public static int findNeutralHotbarSlot(PlayerInventory inventory, int exclude) {
        if (inventory == null) {
            return -1;
        }
        int bestAir = -1;
        int bestAirDistance = Integer.MAX_VALUE;
        int bestNeutral = -1;
        int bestNeutralDistance = Integer.MAX_VALUE;
        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            if (slot == exclude) {
                continue;
            }
            ItemStack stack = inventory.getStack(slot);
            int distance = Math.abs(slot - exclude);
            if (stack.isEmpty()) {
                if (distance < bestAirDistance) {
                    bestAirDistance = distance;
                    bestAir = slot;
                }
            } else if (isPlaceholder(stack)) {
                if (distance < bestNeutralDistance) {
                    bestNeutralDistance = distance;
                    bestNeutral = slot;
                }
            }
        }
        return bestAir >= 0 ? bestAir : bestNeutral;
    }

    /**
     * 在主背包里找一个中性物品，返回 {@link PlayerInventory} 索引，找不到返回 -1。
     *
     * <p>快捷栏塞满时用它：与背包里的中性物品交换，手上自然变成占位物，武器暂存进背包，
     * 松开右键再换回来。判定与 {@link #findNeutralHotbarSlot} 完全一致。</p>
     */
    public static int findNeutralInventorySlot(PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        for (int slot = HOTBAR_SIZE; slot < PlayerInventory.MAIN_SIZE; slot++) {
            ItemStack stack = inventory.getStack(slot);
            if (!stack.isEmpty() && isPlaceholder(stack)) {
                return slot;
            }
        }
        return -1;
    }

    /** 在主背包（不含快捷栏）里找一格空格，返回 {@link PlayerInventory} 索引，找不到返回 -1。 */
    public static int findEmptyInventorySlot(PlayerInventory inventory) {
        if (inventory == null) {
            return -1;
        }
        for (int slot = HOTBAR_SIZE; slot < PlayerInventory.MAIN_SIZE; slot++) {
            if (inventory.getStack(slot).isEmpty()) {
                return slot;
            }
        }
        return -1;
    }

    /** 读取某一附魔的等级，找不到返回 0。 */
    public static int level(ItemStack stack, net.minecraft.registry.RegistryKey<Enchantment> key) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        for (Map.Entry<RegistryEntry<Enchantment>, Integer> entry : stack.getEnchantments().getEnchantmentEntries()) {
            if (entry.getKey().matchesKey(key)) {
                return entry.getValue();
            }
        }
        return 0;
    }
}
