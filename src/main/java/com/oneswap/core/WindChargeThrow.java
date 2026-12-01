package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.WindChargeMode;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 风弹一键投掷（默认按键 C）。
 *
 * <p>目的很具体：站在地上、或正在下落时按一下 C，脚边炸一发风弹把自己弹起来，
 * 于是鞘翅有了起跳高度、重锤有了跌距。两次投掷共用一个入口，靠
 * {@link OneSwapConfig#windChargeMode} 决定视角归谁管。</p>
 *
 * <h2>两条路径</h2>
 * <ul>
 *   <li><b>手动</b>：只做「切到快捷栏里的风弹 → 用玩家自己的视角丢出去 → 切回原来的槽」。
 *       投掷角度、要不要低头、丢完往哪飞，全交给玩家。</li>
 *   <li><b>自动</b>：同上，但出手角度不跟镜头走——交互包里的俯角被改写成
 *       {@link OneSwapConfig#windChargeAimPitch}（默认 90°，正下方），玩家的视角<b>一格都不动</b>。</li>
 * </ul>
 *
 * <h2>自动模式是怎么做到的</h2>
 * <p>风弹的实体是<b>只在服务端生成</b>的：{@code WindChargeItem#use} 里那句
 * {@code world instanceof ServerWorld} 把生成包得死死的，客户端这一侧只播个音效、加一条统计、
 * 把手里那摞数字减一。也就是说「往哪扔」这件事完全由<b>服务端那一刻的玩家朝向</b>决定，
 * 客户端改自己的 {@code pitch} 字段对服务端没有任何影响——除了通过交互包把它送过去。</p>
 *
 * <p>而 {@code ServerboundPlayerInteractItemPacket} 恰好就带着 yaw / pitch 两个字段。1.21.11 的
 * {@code ServerPlayNetworkHandler#onPlayerInteractItem} 是这么用的（逐条对着字节码核过）：</p>
 *
 * <pre>{@code
 * float yaw   = MathHelper.wrapDegrees(packet.getYaw());
 * float pitch = MathHelper.wrapDegrees(packet.getPitch());
 * if (pitch != player.getPitch() || yaw != player.getYaw()) {
 *     player.setAngles(yaw, pitch);      // 先按包里的角度看过去
 * }
 * player.interactionManager.interactItem(player, world, stack, hand);   // 再出手
 * }</pre>
 *
 * <p>这套设计本来就是给「客户端预测与真实视角之间有偏差」用的，于是自动模式什么都不用绕：
 * 正常调 {@code interactItem}，只在包出网之前把它的 pitch 换成我们想要的值
 * （见 {@code PlayerInteractItemC2SPacketAccessor} 与
 * {@code ClientCommonNetworkHandlerMixin}）。服务端照着 90° 出手，风弹从眼高笔直砸到脚边，
 * 爆炸把玩家往上顶；玩家的镜头、{@code ClientPlayerEntity} 的 yaw/pitch 字段、
 * 这一 tick 的移动包，全都没有被碰过。</p>
 *
 * <p>顺带说明为什么<b>不</b>用更直觉的两种做法：</p>
 * <ul>
 *   <li><b>改 {@code player.setPitch(90)} 再调回</b>：{@code setAngles}/{@code setPitch} 会把
 *       {@code prevPitch} 一起掀翻，摄像机插值 {@code lerp(tickDelta, prevPitch, pitch)} 会当场
 *       抖一帧；而且改的是真实朝向，别的模组、移动包、射线检测都会跟着看到这 90°。</li>
 *   <li><b>自己在服务端造一个风弹实体</b>：客户端没有这个权限，真要做只能靠自定义网络包 + 服务端
 *       插件，既不「不作弊」，也不是纯客户端模组该干的事。这里只是把原版包里的一个 float 换成
 *       玩家低头时本来就会发的值，物品照常从背包里扣。</li>
 * </ul>
 *
 * <h2>投掷前后</h2>
 * <ul>
 *   <li>风弹只在<b>快捷栏 0-8</b> 里找：它是一次性消耗品，投掷的同一 tick 里再去做「背包→快捷栏」
 *       的真实搬运，会撞上服务端的 revision 重同步（{@code interactItem} 结束时原版会
 *       {@code syncState()}），格子会闪一下。想在背包里也能用，把它摆进快捷栏就行。</li>
 *   <li>投完立刻切回原来那一格（可关）：投掷只是手段，玩家接下来要么按空格滑翔、要么左键砸下去，
 *       手上该是他自己的剑 / 锤。</li>
 *   <li>节奏由风弹自己的物品冷却兜底：客户端先读 {@code ItemCooldownManager}，服务端在
 *       {@code ServerPlayerInteractionManager#interactItem} 里也会再挡一次，两边都不放行就一个包
 *       都不发。另外再加一道 200ms 的自计时，免得冷却同步那半个来回里连发两包。</li>
 * </ul>
 */
public final class WindChargeThrow {
    private static final WindChargeThrow INSTANCE = new WindChargeThrow();

    private static final Logger LOGGER = LoggerFactory.getLogger("oneswap");

    /**
     * 两次投掷之间的最短间隔（200ms）。
     *
     * <p>风弹本身有物品冷却（服务端在 {@code interactItem} 里查 {@code ItemCooldownManager}），
     * 客户端这一份冷却要等 {@code ItemCooldownUpdateS2CPacket} 落地才准。这道自计时只管
     * 「冷却包还在路上」那半个来回，避免一次按键被连点成两个包。</p>
     */
    private static final long MIN_INTERVAL_NANOS = 200_000_000L;

    /**
     * 下一次交互包要改写成什么俯角；{@code null} 表示原样放行。
     *
     * <p>只会在客户端线程上被写、被读，而且写入与消费都在同一次
     * {@code interactionManager.interactItem} 调用里，所以不需要任何同步——它更像一个
     * 「这一次调用专用的参数」，而不是跨 tick 的状态。发完（或抛异常）立刻清空。</p>
     */
    private static Float pendingAimPitch;

    /** 上一次投掷的时刻，配合 {@link #MIN_INTERVAL_NANOS}。 */
    private long lastThrowNanos;

    private WindChargeThrow() {
    }

    public static WindChargeThrow getInstance() {
        return INSTANCE;
    }

    /** 一次投掷的结果，调用方据此决定要不要给提示。 */
    public enum Result {
        /** 风弹已经出手（包已发出，服务端负责生成实体）。 */
        THROWN,
        /** 快捷栏里一颗风弹都没有。 */
        NO_CHARGE,
        /** 条件不满足（没开功能、开着界面、正在用物品、冷却中……），静默忽略。 */
        BLOCKED
    }

    // ═══════════════════════════════════════════════════════════════
    // 对外入口
    // ═══════════════════════════════════════════════════════════════

    /**
     * 投一颗风弹。所有前置判定都排在换槽之前，判定不过就一格都不动。
     *
     * <p>顺序是：找风弹 → 冷却门禁 → 切槽 → （自动模式）挂上俯角改写 → 发交互包 → 切回原槽。
     * 最后一步即使这一发没打出去也会做，免得玩家看到一个「切到风弹就不动了」的主手。</p>
     */
    public Result throwOne(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.windChargeThrow) {
            return Result.BLOCKED;
        }
        if (mc == null || mc.player == null || mc.world == null
                || mc.interactionManager == null || mc.options == null) {
            return Result.BLOCKED;
        }
        ClientPlayerEntity player = mc.player;
        if (player.isSpectator() || !player.isAlive()) {
            return Result.BLOCKED;
        }
        // 任何界面（背包、箱子、本模组配置页）都意味着输入归界面，这时候按 C 不该投弹
        if (mc.currentScreen != null) {
            return Result.BLOCKED;
        }
        // 正在拉弓 / 进食 / 举盾：换手会把这段动作打断，和「换槽中断使用」是两回事，这里直接不掺和
        if (player.isUsingItem()) {
            return Result.BLOCKED;
        }
        // 正在挖方块：主手归挖掘，切走会中断进度
        if (mc.interactionManager.isBreakingBlock()) {
            return Result.BLOCKED;
        }

        PlayerInventory inventory = player.getInventory();
        int current = inventory.getSelectedSlot();
        int slot = findChargeSlot(inventory, current);
        if (slot < 0) {
            return Result.NO_CHARGE;
        }
        if (isCoolingDown(player, inventory.getStack(slot)) || !intervalElapsed()) {
            return Result.BLOCKED;
        }

        if (slot != current && !SlotSwitcher.switchTo(mc, player, slot)) {
            return Result.BLOCKED;
        }

        boolean auto = cfg.windChargeMode == WindChargeMode.AUTO;
        if (auto) {
            pendingAimPitch = (float) Math.max(0, Math.min(90, cfg.windChargeAimPitch));
        }
        boolean fired;
        try {
            fired = fire(mc, player);
        } finally {
            // 无论这一发有没有发出去，标记都必须落地：留着它会让下一次普通右键也改了角度
            pendingAimPitch = null;
        }
        lastThrowNanos = System.nanoTime();

        if (cfg.windChargeReturnSlot && slot != current) {
            SlotSwitcher.switchTo(mc, player, current);
        }
        return fired ? Result.THROWN : Result.BLOCKED;
    }

    /**
     * 取走这一次要用的俯角；没有待改写的俯角（手动模式、或这一发包不是我们发的）返回 null。
     *
     * <p>由 {@code ClientCommonNetworkHandlerMixin} 在
     * {@code ClientCommonNetworkHandler#sendPacket} 的 HEAD 调一次。取走即清空，所以同一颗风弹
     * 只会影响<b>一个</b>包——后续的右键、别人发的包都不会被顺带改掉。</p>
     *
     * <p>只认主手：自动模式的投掷永远走 {@code Hand.MAIN_HAND}，副手的交互包一个都不该碰。</p>
     */
    public static Float consumeAimPitch(Hand hand) {
        if (hand != Hand.MAIN_HAND) {
            return null;
        }
        Float pitch = pendingAimPitch;
        pendingAimPitch = null;
        return pitch;
    }

    /** 断线、换世界、死亡：状态清空。 */
    public void reset() {
        pendingAimPitch = null;
        lastThrowNanos = 0L;
    }

    // ═══════════════════════════════════════════════════════════════
    // 内部
    // ═══════════════════════════════════════════════════════════════

    /**
     * 发一次 {@code interactItem}。
     *
     * <p>直接调 {@code ClientPlayerInteractionManager#interactItem}，不走
     * {@code MinecraftClient#doItemUse}：后者会先看准星、再依次尝试方块与实体交互，而我们只要
     * 「用一下手上这颗风弹」。这条路也正是原版 {@code doItemUse} 落到物品使用时的第一步，
     * 序列号、挥手动画、预测（{@code ItemStack#use} 与扣数量）全都照旧。</p>
     *
     * <p>风弹的服务端生成发生在 {@code WindChargeItem#use} 里，客户端这一支只做音效与统计，
     * 所以这里能做的只有「把包发出去」，真正的实体要等服务端那一 tick 走完。</p>
     */
    private static boolean fire(MinecraftClient mc, ClientPlayerEntity player) {
        if (mc.interactionManager == null) {
            return false;
        }
        // 自动模式的俯角改写只对风弹成立；手上不是风弹就一根手指都别动
        if (!isWindCharge(player.getMainHandStack())) {
            return false;
        }
        try {
            ActionResult result = mc.interactionManager.interactItem(player, Hand.MAIN_HAND);
            if (result.isAccepted()) {
                player.swingHand(Hand.MAIN_HAND);
            }
            return true;
        } catch (Throwable t) {
            LOGGER.warn("[OneSwap] Failed to throw a wind charge", t);
            return false;
        }
    }

    /**
     * 在快捷栏里找一颗风弹。
     *
     * <p>当前选中的格优先：已经攥在手上就别再跳一次格子。其余按槽号从左到右取第一颗——
     * 风弹之间没有品质差别，不需要像选锤那样打分。</p>
     */
    private static int findChargeSlot(PlayerInventory inventory, int current) {
        if (inventory == null) {
            return -1;
        }
        if (isWindCharge(inventory.getStack(current))) {
            return current;
        }
        for (int slot = 0; slot < WeaponScanner.HOTBAR_SIZE; slot++) {
            if (isWindCharge(inventory.getStack(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private static boolean isWindCharge(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.isOf(Items.WIND_CHARGE);
    }

    /** 原版的物品冷却。客户端这一份由 {@code ItemCooldownUpdateS2CPacket} 同步。 */
    private static boolean isCoolingDown(ClientPlayerEntity player, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return true;
        }
        return player.getItemCooldownManager().isCoolingDown(stack);
    }

    private boolean intervalElapsed() {
        return System.nanoTime() - lastThrowNanos >= MIN_INTERVAL_NANOS;
    }
}
