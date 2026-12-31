package com.oneswap.core;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LungeDirectionTest {
    @Test
    void everyKeyPairRetainsItsHorizontalAttackDirection() {
        for (int forward = -1; forward <= 1; forward++) {
            for (int side = -1; side <= 1; side++) {
                float yaw = LungeDirection.yawOffset(forward, side);
                var expected = forward == 0 && side == 0 ? new Vec3d(0, 0, 1) : new Vec3d(side, 0, forward).normalize();
                assertEquals(0, Vec3d.fromPolar(0, yaw).distanceTo(expected), 0.0003);
            }
        }
    }
}
