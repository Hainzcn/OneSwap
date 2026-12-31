package com.oneswap.config;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CombatModeTest {
    @Test
    void existingGlidePreviewFollowsAirLandingAndNewSettingsHavePrecedence() {
        var old = OneSwapConfig.decode(JsonParser.parseString("{\"divePreview\":true,\"maceLeadMs\":100}"));
        assertTrue(old.migrated());
        assertTrue(old.config().airLanding);
        assertEquals(100, old.config().maceLeadMs);
        var next = OneSwapConfig.decode(JsonParser.parseString("{\"airLanding\":false,\"divePreview\":true}"));
        assertFalse(next.config().airLanding);
    }


    @Test
    void removingLungePreviewDoesNotEnableAirLandingOrChangeSpearSettings() {
        var gson = new Gson();
        var profile = gson.toJsonTree(OneSwapConfig.defaults()).getAsJsonObject();
        profile.addProperty("lungePreview", true);
        profile.addProperty("airLanding", false);
        profile.addProperty("spearDirectionalLunge", true);
        var decoded = OneSwapConfig.decode(profile);
        assertTrue(decoded.migrated());
        assertFalse(decoded.config().airLanding);
        assertTrue(decoded.config().spearDirectionalLunge);
        var saved = gson.toJsonTree(decoded.config()).getAsJsonObject();
        assertFalse(saved.has("lungePreview"));
        assertFalse(OneSwapConfig.decode(saved).migrated());
    }

    @Test
    void missingSwitchCannotOptAnExistingProfileIntoCheats() {
        OneSwapConfig cfg = OneSwapConfig.decode(JsonParser.parseString("""
                {"spearDirectionalLunge":true,"pearlCatch":true,"spearResetLungeCooldown":true}
                """)).config();
        assertNormal(cfg);
        assertTrue(cfg.maceSwap && cfg.spearSwap && cfg.windChargeThrow && cfg.pearlThrow && cfg.shieldSlam);
    }

    @Test
    void oldProfileGetsReadOnlyDefaultsAndOpacityIsBounded() {
        var cfg = OneSwapConfig.decode(JsonParser.parseString("{\"heatOpacity\":120}")).config();
        assertFalse(cfg.aimHeat);
        assertFalse(cfg.showAimHeat());
        assertTrue(cfg.aimTrail);
        assertEquals(10, cfg.aimWidth);
        assertTrue(cfg.targetLock);
        assertEquals(3, cfg.secondaryCount);
        assertEquals(85, cfg.markerView);
        assertEquals(200, cfg.maceLeadMs);
        assertEquals(0, OneSwapConfig.decode(JsonParser.parseString("{\"maceLeadMs\":-1}")).config().maceLeadMs);
        assertEquals(500, OneSwapConfig.decode(JsonParser.parseString("{\"maceLeadMs\":510}")).config().maceLeadMs);
        assertEquals(30, OneSwapConfig.decode(JsonParser.parseString("{\"markerView\":-1}")).config().markerView);
        assertEquals(100, OneSwapConfig.decode(JsonParser.parseString("{\"markerView\":120}")).config().markerView);
        assertEquals(0, OneSwapConfig.decode(JsonParser.parseString("{\"secondaryCount\":-1}")).config().secondaryCount);
        assertEquals(7, OneSwapConfig.decode(JsonParser.parseString("{\"secondaryCount\":8}")).config().secondaryCount);
        assertEquals(1, cfg.aimThickness);
        var saved = OneSwapConfig.decode(JsonParser.parseString("""
                {"aimHeat":true,"aimWidth":25,"aimThickness":-2}
                """)).config();
        assertTrue(saved.aimHeat);
        assertTrue(saved.showAimHeat());
        saved.heatOpacity = 0;
        assertFalse(saved.showAimHeat());
        assertEquals(24, saved.aimWidth);
        assertEquals(1, saved.aimThickness);
        assertFalse(cfg.aimStats || cfg.projectileTrail || cfg.targetTrail || cfg.combatForecast);
        assertEquals(100, cfg.heatOpacity);
        assertEquals(75, OneSwapConfig.defaults().heatOpacity);
        assertEquals(50, cfg.aimSmoothing);
        assertEquals(0, OneSwapConfig.decode(JsonParser.parseString("{\"aimSmoothing\":-10}")).config().aimSmoothing);
        assertEquals(100, OneSwapConfig.decode(JsonParser.parseString("{\"aimSmoothing\":101}")).config().aimSmoothing);
        assertNormal(cfg);
    }

    @Test
    void assistRequiresExplicitConsentAndAVisibleHud() {
        var cfg = OneSwapConfig.decode(JsonParser.parseString("{\"cheatsEnabled\":true}")).config();
        assertFalse(cfg.aimAssist);
        assertTrue(cfg.assistKeyRequired);
        assertEquals(5, cfg.assistAngle);
        for (int mask = 0; mask < 16; mask++) {
            cfg.enabled = (mask & 1) != 0;
            cfg.cheatsEnabled = (mask & 2) != 0;
            cfg.hudEnabled = (mask & 4) != 0;
            cfg.aimAssist = (mask & 8) != 0;
            cfg.assistKeyRequired = true;
            assertEquals(mask == 15, cfg.assistActive(true));
            assertFalse(cfg.assistActive(false));
            cfg.assistKeyRequired = false;
            assertEquals(mask == 15, cfg.assistActive(false));
            assertEquals(mask == 15, cfg.assistActive(true));
        }
        assertEquals(1, OneSwapConfig.decode(JsonParser.parseString("{\"assistAngle\":-5}")).config().assistAngle);
        assertEquals(15, OneSwapConfig.decode(JsonParser.parseString("{\"assistAngle\":180}")).config().assistAngle);
    }

    @Test
    void entityListsUseTheSameIdsOnDiskAndInTheEditor() {
        var entries = List.of(" phantom ", "minecraft:phantom", "other:phantom", "other:missing", "INVALID", "");
        var expected = List.of("minecraft:phantom", "other:phantom", "other:missing", "INVALID");
        assertEquals(expected, OneSwapConfig.markerEntries(entries));
        var cfg = OneSwapConfig.decode(JsonParser.parseString("""
                {"markerOnly":true,"markerWhitelist":[" phantom ","minecraft:phantom","other:phantom",
                "other:missing","INVALID",null,""],"markerBlacklist":["slime"],"spearBlacklist":["phantom"]}
                """)).config();
        assertEquals(expected, cfg.markerWhitelist);
        assertEquals(List.of("minecraft:slime"), cfg.markerBlacklist);
        assertTrue(cfg.spearBlacklist.contains("phantom"));
        assertTrue(cfg.markerOnly);
    }

    @Test
    void oldProfilesAndDisplaySettingsNeverAuthorizeOffhandOrAutomaticDetach() {
        var profile = OneSwapConfig.decode(JsonParser.parseString("""
                {"cheatsEnabled":true,"aimAssist":true,"smartLowHealth":80,"smartRecoverHealth":-3,
                 "markerWhitelist":null,"markerBlacklist":["  ",null," minecraft:phantom ","mod:unknown"]}
                """)).config();
        assertTrue(profile.threatAwareness);
        var disabled = OneSwapConfig.decode(JsonParser.parseString("""
                {"threatAwareness":false,"incomingAim":true,"incomingPaths":true}
                """)).config();
        assertFalse(disabled.threatAwareness);
        assertTrue(disabled.incomingAim && disabled.incomingPaths);
        assertFalse(profile.assistDetach || profile.smartOffhand || profile.markerOnly || profile.ignorePets
                || profile.hideTeammates || profile.ignorePassive || profile.targetHealth
                || profile.pearlLanding || profile.incomingAim || profile.incomingPaths || profile.dangerWarning || profile.airLanding);
        assertEquals(39, profile.smartLowHealth);
        assertEquals(40, profile.smartRecoverHealth);
        assertEquals(List.of(), profile.markerWhitelist);
        assertEquals(List.of("minecraft:phantom", "mod:unknown"), profile.markerBlacklist);
        for (int mask = 0; mask < 128; mask++) {
            profile.enabled = (mask & 1) != 0;
            profile.cheatsEnabled = (mask & 2) != 0;
            profile.hudEnabled = (mask & 4) != 0;
            profile.aimAssist = (mask & 8) != 0;
            profile.elytraSwap = (mask & 16) != 0;
            profile.assistDetach = (mask & 32) != 0;
            profile.smartOffhand = (mask & 64) != 0;
            profile.maceGuide = profile.airLanding = false;
            profile.assistKeyRequired = true;
            assertEquals((mask & 67) == 67, profile.smartActive());
            assertEquals((mask & 63) == 63, profile.canAssistDetach(true));
            assertFalse(profile.canAssistDetach(false));
            profile.assistKeyRequired = false;
            assertEquals((mask & 63) == 63, profile.canAssistDetach(false));
        }
    }

    @Test
    void changingModesDoesNotDestroyFeaturePreferences() {
        OneSwapConfig cfg = OneSwapConfig.defaults();
        assertNormal(cfg);
        cfg.cheatsEnabled = true;
        assertTrue(cfg.autoSlam() && cfg.directionalLunge() && cfg.resetLungeCharge()
                && cfg.autoWindCharge() && cfg.autoPearlCatch());
        cfg.enabled = false;
        assertNormal(cfg);
        cfg.enabled = true;
        cfg.windChargeMode = WindChargeMode.MANUAL;
        cfg.spearDirectionalLunge = false;
        cfg.cheatsEnabled = false;
        assertNormal(cfg);
        cfg.cheatsEnabled = true;
        assertTrue(cfg.autoPearlCatch());
        assertFalse(cfg.autoWindCharge());
        assertFalse(cfg.directionalLunge());
    }

    @Test
    void displayDoesNotEnableActionsAndDisablingDisplayKeepsBasicSwaps() {
        OneSwapConfig cfg = OneSwapConfig.defaults();
        assertTrue(cfg.hudActive() && cfg.maceGuide && cfg.pearlGuide && cfg.arrowGuide && cfg.landingGuide && cfg.enemyMarks);
        cfg.landingMode = LandingMode.WATER_FIRST;
        cfg.autoTotem = true;
        assertNormal(cfg);
        cfg.hudEnabled = false;
        assertFalse(cfg.hudActive());
        assertTrue(cfg.maceSwap && cfg.spearSwap);
        cfg.cheatsEnabled = true;
        assertTrue(cfg.autoLanding() && cfg.autoRefill() && cfg.autoDiagonalPearl());
        cfg.hudEnabled = true;
        cfg.enabled = false;
        assertFalse(cfg.hudActive());
        assertNormal(cfg);
    }

    @Test
    void migrationAndListSanitizingUseTheSamePathAsProfileLoading() {
        var loaded = OneSwapConfig.decode(JsonParser.parseString("""
                {"spearBackLunge":false, "returnDelayTicks":3, "minDelayTicks":-20, "maxDelayTicks":200,
                 "spearWhitelist":[null, " ", " minecraft:air ", "#minecraft:swords"], "spearBlacklist":null}
                """));
        assertTrue(loaded.migrated());
        var cfg = loaded.config();
        assertNormal(cfg);
        assertFalse(cfg.spearDirectionalLunge);
        assertEquals(150, cfg.returnDelayMs);
        assertEquals(0, cfg.minDelayMs);
        assertEquals(500, cfg.maxDelayMs);
        assertEquals(List.of("minecraft:air", "#minecraft:swords"), cfg.spearWhitelist);
        assertEquals(OneSwapConfig.defaultSpearFilter(SpearFilterMode.BLACKLIST), cfg.spearBlacklist);
        var repeated = OneSwapConfig.decode(new Gson().toJsonTree(cfg));
        assertFalse(repeated.migrated());
        assertEquals(cfg.spearWhitelist, repeated.config().spearWhitelist);
    }

    @Test
    void invalidEnumsAndOutOfRangeManualEditsStayWithinPhysicalSettings() {
        var cfg = OneSwapConfig.decode(JsonParser.parseString("""
                {"landingMode":"unsupported", "landingMinFall":-3, "utilityDelayMs":9999, "diagonalHeight":50,
                 "windChargeAimPitch":-90, "pearlCatchDelayTicks":0, "stunSlamDelayTicks":999}
                """)).config();
        assertEquals(LandingMode.OFF, cfg.landingMode);
        assertEquals(4, cfg.landingMinFall);
        assertEquals(150, cfg.utilityDelayMs);
        assertEquals(24, cfg.diagonalHeight);
        assertEquals(0, cfg.windChargeAimPitch);
        assertEquals(1, cfg.pearlCatchDelayTicks);
        assertEquals(5, cfg.stunSlamDelayTicks);
        assertThrows(JsonParseException.class, () -> OneSwapConfig.decode(JsonParser.parseString("[]")));
    }

    private static void assertNormal(OneSwapConfig cfg) {
        assertFalse(cfg.cheatsActive());
        assertFalse(cfg.assistActive(true));
        assertFalse(cfg.directionalLunge());
        assertFalse(cfg.resetLungeCharge());
        assertFalse(cfg.autoSlam());
        assertFalse(cfg.autoWindCharge());
        assertFalse(cfg.autoPearlCatch());
        assertFalse(cfg.autoDiagonalPearl());
        assertFalse(cfg.autoLanding());
        assertFalse(cfg.autoRefill());
        assertFalse(cfg.smartActive());
        assertFalse(cfg.canAssistDetach(true));
    }
}
