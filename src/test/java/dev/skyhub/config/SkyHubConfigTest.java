package dev.skyhub.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SkyHubConfigTest {

    @Test
    void defaultsAllowAllModsAndNoFavorites() {
        SkyHubConfig cfg = SkyHubConfig.fromJson("{}");
        assertTrue(cfg.isModEnabled("skyhanni"));
        assertTrue(cfg.isModEnabled("brand_new_custom_mod"));
        assertFalse(cfg.isModFavorite("skyhanni"));
        assertTrue(cfg.disabledMods().isEmpty());
        assertTrue(cfg.favoriteMods().isEmpty());
    }

    @Test
    void togglesModEnabledAndFavoritesAndRoundTripsJson() {
        SkyHubConfig cfg = SkyHubConfig.fromJson("{}");

        assertFalse(cfg.toggleModEnabled("sodium"));
        assertFalse(cfg.isModEnabled("sodium"));
        assertTrue(cfg.toggleModFavorite("skyhanni"));
        assertTrue(cfg.isModFavorite("skyhanni"));

        SkyHubConfig reloaded = SkyHubConfig.fromJson(cfg.toJson());
        assertFalse(reloaded.isModEnabled("sodium"));
        assertTrue(reloaded.isModEnabled("skyhanni"));
        assertTrue(reloaded.isModFavorite("skyhanni"));
        assertFalse(reloaded.isModFavorite("sodium"));

        assertTrue(reloaded.toggleModEnabled("sodium"));
        assertTrue(reloaded.isModEnabled("sodium"));
        assertFalse(reloaded.toggleModFavorite("skyhanni"));
        assertFalse(reloaded.isModFavorite("skyhanni"));
    }

    @Test
    void loadsLegacyConfigWithOnlySkyBlockModsAndNullSetsSafely() {
        String legacyJson = """
            {
              "onlySkyBlockMods": true,
              "disabledMods": null,
              "favoriteMods": null,
              "customMenuFile": "pack.jsonc",
              "hudSnappingDefault": false
            }
            """;

        SkyHubConfig cfg = SkyHubConfig.fromJson(legacyJson);
        assertTrue(cfg.isModEnabled("any_mod"));
        assertFalse(cfg.isModFavorite("any_mod"));
        assertEquals("pack.jsonc", cfg.customMenuFile());
        assertFalse(cfg.hudSnappingDefault());
    }
}
