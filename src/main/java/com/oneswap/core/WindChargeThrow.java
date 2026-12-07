package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.WindChargeMode;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;

/** 投掷快捷栏中的风弹；自动模式仅改写本次主手交互包的俯角，不改变玩家视角。 */
public final class WindChargeThrow {
    private static final WindChargeThrow INSTANCE = new WindChargeThrow();

    /**
     * 落地自动投掷后补跳的延迟（tick），自出手那一 tick 起算。
     *
     * <p>只能晚一 tick：交互包在出手那一 tick 末尾发出，服务端随后生成风弹并在下一 tick 结算
     * 爆炸，把推力叠加到玩家速度上。补跳的输入包必须和这次结算落在同一批服务端 tick 里，
     * 起跳速度才会被一起叠进去；再往后推力已经单独结算，原版 {@code jump} 的 max 取值
     * 只保留既有速度，补跳等于空动作。</p>
     */
    private static final int LAUNCH_JUMP_DELAY_TICKS = 1;

    /** 落地投掷后等待补跳的玩家；为 null 表示没有排队的补跳。 */
    private ClientPlayerEntity launchPlayer;
    /** 还剩几 tick 才点亮 jump；0 表示已到期或没有排队。 */
    private int launchTicks;

    private WindChargeThrow() {
    }

    public static WindChargeThrow getInstance() {
        return INSTANCE;
    }

    /** 前置条件通过后投掷，并按配置恢复原快捷栏。 */
    public QuickThrow.Result throwOne(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || !cfg.windChargeThrow) {
            return QuickThrow.Result.BLOCKED;
        }
        QuickThrow.Aim aim = cfg.windChargeMode == WindChargeMode.AUTO
                ? QuickThrow.Aim.pitch(cfg.windChargeAimPitch)
                : null;
        QuickThrow.Result result = QuickThrow.perform(mc, QuickThrow.WIND_CHARGE, aim,
                cfg.windChargeReturnSlot);
        if (result == QuickThrow.Result.THROWN) {
            scheduleLaunchJump(mc.player, cfg);
        }
        return result;
    }

    /**
     * 每 tick 头部推进落地补跳：先出手，延迟到期再点亮一次 jump。
     *
     * <p>目标失效（换人、换世界、死亡）即作废。到期时玩家已离地就丢弃请求，
     * 不为滞空、滑翔、下落状态制造跳跃事件。</p>
     */
    public void onClientTick(MinecraftClient mc) {
        if (launchTicks <= 0) {
            return;
        }
        ClientPlayerEntity player = mc.player;
        if (player == null || player != launchPlayer || mc.world == null || !player.isAlive()) {
            cancelLaunch();
            return;
        }
        if (--launchTicks == 0) {
            cancelLaunch();
            if (player.isOnGround()) {
                JumpInjection.request(player, 1);
            }
        }
    }

    /** 断线、换世界、死亡：排队的补跳作废。 */
    public void reset() {
        cancelLaunch();
    }

    /**
     * 落地自动投掷后排队一次补跳。
     *
     * <p>只在自动模式下成立：手动模式的俯角由玩家自己决定，脚下出手与否无从判断，
     * 不替玩家制造跳跃。任何例外情形都先丢弃旧请求，避免上一发遗留的计时落在这一发上。</p>
     */
    private void scheduleLaunchJump(ClientPlayerEntity player, OneSwapConfig cfg) {
        cancelLaunch();
        if (player == null || cfg.windChargeMode != WindChargeMode.AUTO || !player.isOnGround()) {
            return;
        }
        launchPlayer = player;
        launchTicks = LAUNCH_JUMP_DELAY_TICKS;
    }

    private void cancelLaunch() {
        launchPlayer = null;
        launchTicks = 0;
    }
}
