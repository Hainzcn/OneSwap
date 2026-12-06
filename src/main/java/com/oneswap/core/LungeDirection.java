package com.oneswap.core;

import net.minecraft.client.MinecraftClient;

/**
 * 八向突进的方向换算：把 WASD 的按下组合折成「相对视角」的 yaw 偏移。
 *
 * <p>突进冲量取 {@code Entity#getRotationVector()} 的水平分量（附魔数据的
 * {@code coordinate_scale} 把竖直分量清零），所以只要让服务端在这一下读到
 * {@code yaw + 偏移}，位移就会指向对应方向。键位语义沿用原版移动：单键是
 * 0 / ±90 / 180 度，相邻两键取中间的 45 度，相反两键互相抵消后回到 0 度。</p>
 */
public final class LungeDirection {
    private LungeDirection() {
    }

    /**
     * 相对当前视角的 yaw 偏移（度）。返回值恒为 0、±45、±90、±135 或 180。
     *
     * <p>相反方向直接相减抵消，所以同时按住 W 与 S 时前进量为 0，两者都按也不构成
     * 斜向；只有「前进量与横移量至少一个非零」时才赋值。</p>
     */
    public static float yawOffset(MinecraftClient mc) {
        int forward = (mc.options.forwardKey.isPressed() ? 1 : 0)
                - (mc.options.backKey.isPressed() ? 1 : 0);
        int sideways = (mc.options.leftKey.isPressed() ? 1 : 0)
                - (mc.options.rightKey.isPressed() ? 1 : 0);
        if (forward == 0 && sideways == 0) {
            return 0.0f;
        }
        // 原版把输入 (sideways, forward) 按 yaw 旋转到世界坐标：forward 沿视角方向，
        // sideways 为 +1 时落在视角左侧。反推成视角增量就是 atan2(-sideways, forward)。
        return (float) Math.toDegrees(Math.atan2(-sideways, forward));
    }
}
