package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;

/** 突进发包与落点预览共用同一次按键组合的水平偏角。 */
final class LungeDirection {
    private LungeDirection() {}

    static float yawOffset(MinecraftClient mc, OneSwapConfig cfg) {
        if (!cfg.directionalLunge() || mc.player.isGliding() || mc.player.isTouchingWater()) return 0;
        int forward = (mc.options.forwardKey.isPressed() ? 1 : 0) - (mc.options.backKey.isPressed() ? 1 : 0);
        int sideways = (mc.options.leftKey.isPressed() ? 1 : 0) - (mc.options.rightKey.isPressed() ? 1 : 0);
        return yawOffset(forward, sideways);
    }

    static float yawOffset(int forward, int sideways) {
        return forward == 0 && sideways == 0 ? 0 : (float) Math.toDegrees(Math.atan2(-sideways, forward));
    }

    // 1.21.11 的 lunge.json 将视线向量的 Y 分量置零，水平分量不再归一化。
    static Vec3d impulse(float pitch, float yaw, int level) {
        if (level <= 0) return null;
        double speed = 0.458F * level;
        Vec3d boost = Vec3d.fromPolar(pitch, yaw).transformLocalPos(new Vec3d(0, 0, 1)).multiply(speed, 0, speed);
        return boost.horizontalLengthSquared() > 1e-7 ? boost : null;
    }
}
