package com.oneswap.core;

import net.minecraft.client.network.ClientPlayerEntity;

/**
 * 排队的 {@code PlayerInput.jump} 注入。
 *
 * <p>契约：同一时刻最多一个目标与一次待注入的 jump；{@link #request} 覆盖未消费的旧请求。
 * 每个客户端 tick 由 {@code ClientPlayerEntityMixin} 在 {@code Input.tick()} 之后消费一次，
 * 命中后交还控制权给原版跳跃逻辑，不在这里写速度。</p>
 *
 * <p>使命中与否由原版判定：玩家不在上升沿该在的位置（滑翔、已离地）时请求直接作废，
 * 不补发、不重试。</p>
 */
public final class JumpInjection {
    private static ClientPlayerEntity target;
    private static int remainingTicks;

    private JumpInjection() {
    }

    /** 请求 {@code count} tick 的 jump；与目标不符的旧请求在此刻作废。 */
    public static void request(ClientPlayerEntity player, int count) {
        target = count > 0 ? player : null;
        remainingTicks = Math.max(0, count);
    }

    public static boolean isPending(ClientPlayerEntity player) {
        return remainingTicks > 0 && target == player;
    }

    /** 本 tick 是否点亮 jump；每次只消费一 tick。 */
    public static boolean consume(ClientPlayerEntity player) {
        if (!isPending(player)) {
            return false;
        }
        // 滑翔中注入 jump 只会被原版忽略，留在队列里还会顶掉下一次正常请求
        if (player.isGliding()) {
            clear();
            return false;
        }
        if (--remainingTicks == 0) {
            target = null;
        }
        return true;
    }

    public static void clear() {
        target = null;
        remainingTicks = 0;
    }
}
