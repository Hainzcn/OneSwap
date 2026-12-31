package com.oneswap.core;

import com.oneswap.config.LandingMode;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.util.math.Box;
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

    @Test
    void predictedLandingUsesSharedTicksAndVanillaFallRounding() {
        var body = new Box(-0.3, 3, -0.3, 0.3, 4.8, 0.3);
        var motion = new Vec3d(0, -1.5, 0);
        var start = new PlayerPath.Frame(body, new Vec3d(0, 4.62, 0), motion, motion, false, true);
        int[] checked = {0};
        var path = new PlayerPath(start, PlayerPath.falling(0.08, Vec3d.ZERO), (box, move) -> {
            checked[0]++;
            return new Vec3d(0, Math.max(-box.minY, move.y), 0);
        });
        assertNull(path.landing(1));
        var landing = path.landing(5);
        assertEquals(2, landing.tick());
        assertEquals(3, landing.drop(), 1e-6);
        assertEquals(landing, path.landing(10));
        assertEquals(2, checked[0]);
        assertEquals(0, LandingPhysics.damage(3.99, 3, 1));
        assertEquals(1, LandingPhysics.damage(3.9999999, 3, 1));
        assertEquals(3, LandingPhysics.damage(18.5, 3, 0.2F));
        assertEquals(0, LandingPhysics.damage(18.5, 3, 0));
    }
}
