package dev.skyhub.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SkyHubConfigTest {

    @Test
    void loadsBundledDefaultEnabledMods() {
        assertEquals(30, SkyHubConfig.defaultEnabledMods().size());
        assertTrue(SkyHubConfig.defaultEnabledMods().contains("skyhanni"));
        assertTrue(SkyHubConfig.defaultEnabledMods().contains("skyblocker"));
        assertTrue(SkyHubConfig.defaultEnabledMods().contains("dungeonsguide"));
        assertTrue(SkyHubConfig.defaultEnabledMods().contains("chatting"));
        assertTrue(SkyHubConfig.defaultEnabledMods().contains("chattweaks"));
        assertTrue(SkyHubConfig.defaultEnabledMods().contains("iconographic"));
        assertTrue(SkyHubConfig.defaultEnabledMods().contains("firmament"));
        assertFalse(SkyHubConfig.defaultEnabledMods().contains("sodium"));
    }

    @Test
    void defaultsEnableBundledSkyBlockModsAndDisableOthersUntilToggled() {
        SkyHubConfig cfg = SkyHubConfig.fromJson("{}");
        assertTrue(cfg.isModEnabled("skyhanni"));
        assertTrue(cfg.isModEnabled("odin"));
        assertFalse(cfg.isModEnabled("sodium"));
        assertFalse(cfg.isModEnabled("brand_new_custom_mod"));
        assertFalse(cfg.isModFavorite("skyhanni"));
        assertTrue(cfg.enabledMods().isEmpty());
        assertTrue(cfg.disabledMods().isEmpty());
        assertTrue(cfg.favoriteMods().isEmpty());
    }

    @Test
    void togglesDefaultAndNonDefaultModsAndRoundTripsJson() {
        SkyHubConfig cfg = SkyHubConfig.fromJson("{}");

        // Toggle default-ON mod OFF -> recorded in disabledMods
        assertFalse(cfg.toggleModEnabled("skyhanni"));
        assertFalse(cfg.isModEnabled("skyhanni"));
        assertTrue(cfg.disabledMods().contains("skyhanni"));

        // Toggle default-OFF mod ON -> recorded in enabledMods
        assertTrue(cfg.toggleModEnabled("my_new_mod"));
        assertTrue(cfg.isModEnabled("my_new_mod"));
        assertTrue(cfg.enabledMods().contains("my_new_mod"));

        // Star favorite
        assertTrue(cfg.toggleModFavorite("my_new_mod"));
        assertTrue(cfg.isModFavorite("my_new_mod"));

        SkyHubConfig reloaded = SkyHubConfig.fromJson(cfg.toJson());
        assertFalse(reloaded.isModEnabled("skyhanni"));
        assertTrue(reloaded.isModEnabled("skyblocker"));
        assertTrue(reloaded.isModEnabled("my_new_mod"));
        assertTrue(reloaded.isModFavorite("my_new_mod"));

        // Toggling back to defaults clears the override sets cleanly
        assertTrue(reloaded.toggleModEnabled("skyhanni"));
        assertFalse(reloaded.toggleModEnabled("my_new_mod"));
        assertFalse(reloaded.toggleModFavorite("my_new_mod"));
        assertTrue(reloaded.disabledMods().isEmpty());
        assertTrue(reloaded.enabledMods().isEmpty());
        assertTrue(reloaded.favoriteMods().isEmpty());
    }

    @Test
    void loadsLegacyConfigWithOnlySkyBlockModsAndNullSetsSafely() {
        String legacyJson = """
            {
              "onlySkyBlockMods": true,
              "enabledMods": null,
              "disabledMods": null,
              "favoriteMods": null,
              "customMenuFile": "pack.jsonc",
              "hudSnappingDefault": false
            }
            """;

        SkyHubConfig cfg = SkyHubConfig.fromJson(legacyJson);
        assertTrue(cfg.isModEnabled("skyhanni"));
        assertFalse(cfg.isModEnabled("sodium"));
        assertFalse(cfg.isModFavorite("skyhanni"));
        assertEquals("pack.jsonc", cfg.customMenuFile());
        assertFalse(cfg.hudSnappingDefault());
    }
}
