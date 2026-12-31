package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;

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
}
