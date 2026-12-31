package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ThreatAwareness.State;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MarkerPolicyTest {
    @Test
    void explicitTypeRulesOutrankMarksAndRelations() {
        var cfg = OneSwapConfig.defaults();
        var pet = new MarkerPolicy.Relation(false, true, true, State.NONE, false);
        var other = new MarkerPolicy.Relation(false, false, true, State.NONE, false);
        var attacker = new MarkerPolicy.Relation(false, true, true, State.RED, false);
        var teammate = new MarkerPolicy.Relation(true, false, false, State.NONE, false);
        String wolf = "minecraft:wolf";
        assertTrue(pet.shown(cfg, wolf, false));
        cfg.ignorePets = true;
        assertFalse(pet.shown(cfg, wolf, false));
        assertTrue(other.shown(cfg, wolf, false));
        cfg.ignorePassive = true;
        assertFalse(other.shown(cfg, wolf, false));
        assertTrue(pet.shown(cfg, wolf, true));
        assertTrue(attacker.shown(cfg, wolf, false));
        cfg.markerBlacklist.add(wolf);
        assertFalse(attacker.shown(cfg, wolf, true));
        assertTrue(teammate.shown(cfg, "minecraft:player", false));
        cfg.hideTeammates = true;
        assertFalse(teammate.shown(cfg, "minecraft:player", true));
        cfg.markerOnly = true;
        assertFalse(attacker.shown(cfg, wolf, true));
        cfg.markerWhitelist.add("absent:future_type");
        assertFalse(attacker.shown(cfg, wolf, true));
        cfg.markerWhitelist.add(wolf);
        assertTrue(attacker.shown(cfg, wolf, false));
        assertTrue(cfg.spearWhitelist.stream().noneMatch(wolf::equals));
    }

    @Test
    void hiddenFrontRowStillInterceptsTheArrowButAnArcCanPassOverIt() {
        UUID pet = new UUID(1, 1);
        var box = new Box(-0.5, 0, 1, 0.5, 1, 2);
        var body = new ProjectilePath.Body(pet, box, Vec3d.ZERO, null);
        var from = new Vec3d(0, 0.7, 0);
        assertEquals(pet, ProjectilePath.first(null, List.of(body), from,
                from.add(0, 0, 3), 0, 1, 0, java.util.Set.of()).entity());
        assertNull(ProjectilePath.first(null, List.of(body), from, from.add(0, 1.5, 3), 0, 1, 0, java.util.Set.of()));
    }
}
