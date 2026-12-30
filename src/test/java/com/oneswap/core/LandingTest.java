package com.oneswap.core;

import com.oneswap.config.LandingMode;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import static com.oneswap.config.LandingMode.Tool.*;
import static org.junit.jupiter.api.Assertions.*;

class LandingTest {
    @Test
    void bothSwitchesAreRequiredAndModesRespectAvailableTools() {
        OneSwapConfig config = OneSwapConfig.defaults();
        config.cheatsEnabled = true;
        assertFalse(config.autoLanding());
        config.landingMode = LandingMode.WATER_FIRST;
        assertTrue(config.autoLanding());
        config.cheatsEnabled = false;
        assertFalse(config.autoLanding());
        assertEquals(WATER, LandingMode.WATER_FIRST.choose(true, true, true));
        assertEquals(WIND, LandingMode.WIND_FIRST.choose(true, true, true));
        assertEquals(WIND, LandingMode.WATER_FIRST.choose(false, true, false));
        assertEquals(SNOW, LandingMode.WATER_FIRST.choose(false, false, true));
        assertNull(LandingMode.WATER_ONLY.choose(false, true, true));
        assertNull(LandingMode.OFF.choose(true, true, true));
        assertNull(LandingMode.WIND_ONLY.choose(true, false, true));
        assertEquals(SNOW, LandingMode.SNOW_ONLY.choose(true, true, true));
    }

    @Test
    void velocityCompensationLandsAtThePredictedFeet() {
        Vec3d delta = new Vec3d(0.62, -4.02, -0.4);
        Vec3d carry = new Vec3d(0.27, -1.12, -0.14);
        var wind = LandingPhysics.wind(delta, carry);
        assertNotNull(wind);
        Vec3d actual = wind.direction().multiply(1.5).add(carry).multiply(wind.time());
        assertEquals(0, actual.distanceTo(delta), 1e-7);
        assertTrue(LandingPhysics.inWindow(2.4, carry, 0.08, 3, wind.time()));
    }

    @Test
    void avoidPrematureAndLateClutches() {
        Vec3d velocity = new Vec3d(0, -0.6, 0);
        assertFalse(LandingPhysics.inWindow(4, velocity, 0.08, 5, 2));
        assertFalse(LandingPhysics.inWindow(0.3, velocity, 0.08, 1, 1.1));
        assertFalse(LandingPhysics.inWindow(2, velocity, 0.08, 3, Double.NaN));
        assertNull(LandingPhysics.wind(new Vec3d(0, -3, 0), new Vec3d(2, -1, 0)));
        assertNull(LandingPhysics.wind(new Vec3d(0, 1, 0), Vec3d.ZERO));
    }
}
