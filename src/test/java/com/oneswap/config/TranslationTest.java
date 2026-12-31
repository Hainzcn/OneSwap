package com.oneswap.config;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class TranslationTest {
    private static final Pattern PLACEHOLDER = Pattern.compile("%(?:[0-9]+[$])?[ds]");

    @Test
    void bothLanguagesCoverTheSameSettingsMessagesAndArguments() throws IOException {
        JsonObject zh = load("zh_cn");
        JsonObject en = load("en_us");
        assertEquals(zh.keySet(), en.keySet());
        assertFalse(zh.has("oneswap.gui.lungePreview"));
        assertFalse(zh.has("oneswap.gui.lungePreview.tip"));
        for (String key : zh.keySet()) {
            assertEquals(placeholders(zh, key), placeholders(en, key), key);
        }
        for (String setting : List.of("markerOnly", "hideTeammates", "ignorePets", "ignorePassive", "targetHealth",
                "airLanding", "maceLeadMs", "pearlLanding", "threatAwareness", "incomingAim", "incomingPaths", "dangerWarning", "smartOffhand",
                "smartTotem", "smartLowHealth", "smartRecoverHealth", "smartShield", "smartFirework", "assistDetach")) {
            assertTrue(zh.has("oneswap.gui." + setting), setting);
            assertTrue(zh.has("oneswap.gui." + setting + ".tip"), setting);
        }
        for (LandingMode mode : LandingMode.values()) {
            assertTrue(zh.has(mode.labelKey()), mode.labelKey());
        }
    }

    private JsonObject load(String locale) throws IOException {
        try (var stream = getClass().getResourceAsStream("/assets/oneswap/lang/" + locale + ".json")) {
            assertNotNull(stream);
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private List<String> placeholders(JsonObject messages, String key) {
        String text = messages.get(key).getAsString();
        assertFalse(text.isBlank(), key);
        return PLACEHOLDER.matcher(text).results().map(MatchResult::group).sorted().toList();
    }
}
