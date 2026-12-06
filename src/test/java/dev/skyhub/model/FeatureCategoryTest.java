package dev.skyhub.model;

import dev.skyhub.registry.FuzzySearchIndex;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FeatureCategoryTest {

    private static SettingEntry entry(String modId, String category, String subcategory, String name) {
        return SettingEntry.builder()
            .id(modId + ":" + category + ":" + subcategory + ":" + name)
            .modId(modId)
            .modName(modId)
            .category(category)
            .subcategory(subcategory)
            .name(name)
            .type(SettingType.BOOLEAN)
            .access(new SettingAccess() {
                @Override public Object get() { return true; }
                @Override public boolean set(Object v) { return true; }
            })
            .build();
    }

    @Test
    void classifiesSettingsIntoUnifiedSkyBlockTypes() {
        assertEquals(FeatureCategory.MOD_SETTINGS, FeatureCategory.classify(entry("skyhanni", "About", "", "Update Stream")));
        assertEquals(FeatureCategory.MOD_SETTINGS, FeatureCategory.classify(entry("packcore", "General", "", "Config Pack")));
        assertEquals(FeatureCategory.MOD_SETTINGS, FeatureCategory.classify(entry("skyblocker", "Debug", "", "Debug Mode")));
        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(entry("odin", "Floor 7", "Terminals", "Terminal Solver")));
        assertEquals(FeatureCategory.MINING, FeatureCategory.classify(entry("skyhanni", "Mining", "Crystal Hollows", "Powder Tracker")));
        assertEquals(FeatureCategory.FARMING, FeatureCategory.classify(entry("skyhanni", "Garden", "Pests", "Pest Highlighter")));
        assertEquals(FeatureCategory.FISHING, FeatureCategory.classify(entry("feesh", "General", "", "Bobber Counter")));
        assertEquals(FeatureCategory.CRIMSON_ISLE, FeatureCategory.classify(entry("skyhanni", "Crimson Isle", "Ashfang", "Gravity Orbs")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyblocker", "Slayers", "Enderman", "Yang Glyph Warning")));
        assertEquals(FeatureCategory.HUD, FeatureCategory.classify(entry("customscoreboard", "Appearance", "", "Show Purse")));
        assertEquals(FeatureCategory.ECONOMY, FeatureCategory.classify(entry("btrbz", "Flipper", "", "Auto Alert")));
    }

    @Test
    void preventsSlayerSettingsFromLeakingIntoDungeons() {
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyhanni", "Slayer", "Blaze", "Blaze Pillar Warning")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyblocker", "Slayers", "Blaze", "Attunement Highlight")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyhanni", "Combat", "Slayer", "Boss Kill Time")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyhanni", "Slayers", "Boss", "Boss Spawn Alert")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyblocker", "General", "", "Blaze Slayer Dagger Helper")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyhanni", "Rift", "Vampire Slayer", "Steak Display")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyhanni", "Rift", "Riftstalker", "Mania Phase Timer")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("odin", "Skyblock", "Slayer", "Voidgloom Boss Highlight")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyhanni", "Combat", "Dungeons", "Voidgloom Beacon")));
        assertEquals(FeatureCategory.SLAYERS, FeatureCategory.classify(entry("skyhanni", "The End", "Enderman Slayer", "Beacon Alert")));
    }

    @Test
    void normalizesShorthandsCaseInsensitivelyAndRoutesRealWorldMiscLeaks() {
        assertEquals(" f7 ", FeatureCategory.normalizeForMatch("F7"));
        assertEquals(" f7 ", FeatureCategory.normalizeForMatch("f7"));
        assertEquals(" auto f7 ", FeatureCategory.normalizeForMatch("AutoF7"));
        assertEquals(" m7 ", FeatureCategory.normalizeForMatch("M7"));
        assertEquals(" m7 ", FeatureCategory.normalizeForMatch("m7"));
        assertEquals(" i4 ", FeatureCategory.normalizeForMatch("i4"));
        assertEquals(" floor 7 ", FeatureCategory.normalizeForMatch("Floor7"));

        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(entry("odin", "Boss", "Arrows Device", "Arrows Device (Module)")));
        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(entry("odin", "Boss", "Extra Stats", "Show Bits")));
        assertEquals(FeatureCategory.INVENTORY, FeatureCategory.classify(entry("skyhanni", "Misc", "", "Item Log")));

        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(entry("odin", "General", "f7", "Predev Helper")));
        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(entry("odin", "General", "M7", "Relic Timer")));
        assertEquals(FeatureCategory.COMBAT, FeatureCategory.classify(entry("skyhanni", "General", "", "Dark Auction Alert")));
        assertEquals(FeatureCategory.FISHING, FeatureCategory.classify(entry("skyhanni", "General", "", "Coral Fish Helper")));
        assertEquals(FeatureCategory.MINING, FeatureCategory.classify(entry("skyhanni", "General", "", "CH Join")));
        assertEquals(FeatureCategory.HUD, FeatureCategory.classify(entry("skyhanni", "General", "", "Hide Piggy")));
        assertEquals(FeatureCategory.HUD, FeatureCategory.classify(entry("skyhanni", "General", "", "Color Month Names")));
        assertEquals(FeatureCategory.HUD, FeatureCategory.classify(entry("skyhanni", "General", "", "Movement Speed")));
    }

    @Test
    void preservesAuthoritativeCategoriesAndDisambiguatesCrossDomainTerms() {
        // Dungeon puzzles & M7 dragons stay in Dungeons (never stolen by Slayers or The End)
        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(entry("skyblocker", "Dungeons", "Solvers", "Blaze Solver")));
        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(entry("odin", "Floor7", "Dragons", "Dragon Priority")));
        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(entry("skyhanni", "General", "", "Blaze Puzzle Solver")));
        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(entry("odin", "General", "", "Melody Terminal")));

        // Dwarven Puzzler stays in Mining (never stolen by Dungeons "puzzle")
        assertEquals(FeatureCategory.MINING, FeatureCategory.classify(entry("skyhanni", "Mining", "Dwarven Mines", "Puzzler Solver")));
        assertEquals(FeatureCategory.MINING, FeatureCategory.classify(entry("skyblocker", "General", "", "Puzzler Solver")));

        // Crimson Isle bosses stay in Crimson Isle (never stolen by Dungeons "boss")
        assertEquals(FeatureCategory.CRIMSON_ISLE, FeatureCategory.classify(entry("skyhanni", "Crimson Isle", "Bosses", "Magma Boss Timer")));
        assertEquals(FeatureCategory.CRIMSON_ISLE, FeatureCategory.classify(entry("skyhanni", "General", "", "Magma Boss Alert")));
        assertEquals(FeatureCategory.CRIMSON_ISLE, FeatureCategory.classify(entry("odin", "Nether", "Kuudra", "Supply Waypoints")));

        // Melody's Harp is not a Dungeon terminal
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("skyhanni", "Misc", "", "Melody's Harp Solver")));

        // Barn Fishing & Carrot King go to Fishing, not Farming
        assertEquals(FeatureCategory.FISHING, FeatureCategory.classify(entry("skyhanni", "General", "", "Barn Fishing Timer")));
        assertEquals(FeatureCategory.FISHING, FeatureCategory.classify(entry("skyhanni", "General", "", "Carrot King Alert")));

        // Nether Wart goes to Farming, not Crimson Isle; Hot Potato goes to Inventory, not Farming
        assertEquals(FeatureCategory.FARMING, FeatureCategory.classify(entry("skyhanni", "General", "", "Nether Wart Counter")));
        assertEquals(FeatureCategory.INVENTORY, FeatureCategory.classify(entry("skyhanni", "General", "", "Hot Potato Book Value")));

        // Trapper / Trevor / Pelts consistently go to Farming (matching default-by-type.json)
        assertEquals(FeatureCategory.FARMING, FeatureCategory.classify(entry("skyhanni", "General", "Trapper", "Trevor Helper")));
        assertEquals(FeatureCategory.FARMING, FeatureCategory.classify(entry("skyblocker", "General", "", "Pelt Tracker")));

        // Rift non-slayer stays in Combat & Events
        assertEquals(FeatureCategory.COMBAT, FeatureCategory.classify(entry("skyhanni", "Rift", "Enigma Souls", "Soul Waypoints")));
    }

    @Test
    void avoidsSubstringCollisionsAcrossAllCategories() {
        // reforge != forge (Mining)
        assertEquals(FeatureCategory.INVENTORY, FeatureCategory.classify(entry("skyhanni", "General", "", "Reforge Overlay")));
        // damage != mage (Crimson Isle)
        assertEquals(FeatureCategory.COMBAT, FeatureCategory.classify(entry("skyhanni", "General", "", "Damage Indicator")));
        // pickaxe != axe (Foraging)
        assertEquals(FeatureCategory.MINING, FeatureCategory.classify(entry("skyhanni", "General", "", "Pickaxe Ability Cooldown")));
        // repellent != elle (Crimson Isle)
        assertEquals(FeatureCategory.FARMING, FeatureCategory.classify(entry("skyhanni", "Garden", "Pests", "Pest Repellent Timer")));
        // prevent != event (Combat)
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("skyblocker", "Misc", "", "Prevent Accidental Drop")));
        // build/guide/quick != ui (HUD)
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("skyblocker", "Misc", "", "Quick Toggle")));
        // table != tab (HUD), barrier != bar (HUD)
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("skyblocker", "Misc", "", "Stable Mode")));
        // parkour != park (Foraging), dialog != log (Foraging)
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("skyblocker", "Misc", "", "Parkour Timer")));
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("skyblocker", "Misc", "", "Dialog Skip")));
        // competition != pet (Inventory)
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("skyblocker", "Misc", "", "Competition Mode")));
        // Misc & Warps go to General (not HUD)
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("skyblocker", "Quick Navigation", "", "Hub Warp")));
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("modernwarpmenu", "General", "", "Fast Travel")));
        assertEquals(FeatureCategory.GENERAL, FeatureCategory.classify(entry("skyhanni", "Misc", "", "Misc Tweak")));
    }

    @Test
    void formatsLetterDigitIdentifiersCleanly() {
        assertEquals("Floor 7", SettingEntry.formatIdentifier("Floor7"));
        assertEquals("Floor 7", SettingEntry.formatIdentifier("floor7"));
        assertEquals("F7", SettingEntry.formatIdentifier("F7"));
        assertEquals("F7", SettingEntry.formatIdentifier("f7"));
        assertEquals("M7", SettingEntry.formatIdentifier("M7"));
        assertEquals("M7 Relics", SettingEntry.formatIdentifier("m7Relics"));
        assertEquals("I4 Helper", SettingEntry.formatIdentifier("i4Helper"));
    }

    @Test
    void filtersSearchBySelectedFeatureCategory() {
        List<SettingEntry> all = List.of(
            entry("odin", "Dungeons", "Solvers", "Terminal Solver"),
            entry("skyblocker", "Dungeons", "Map", "Dungeon Map"),
            entry("skyhanni", "Garden", "Crops", "Farming Fortune")
        );

        var dungeons = FuzzySearchIndex.filter(all, new FuzzySearchIndex.FilterOptions("", null, FeatureCategory.DUNGEONS, false, true));
        assertEquals(2, dungeons.size());
    }

    @Test
    void classifiesHudWidgetsIntoFeatureTypes() {
        HudWidget mining = HudWidget.builder()
            .id("sh:powder").modId("skyhanni").modName("SkyHanni").name("Powder Tracker").category("Mining")
            .position(() -> 0, () -> 0, x -> {}, y -> {}).build();
        HudWidget dungeon = HudWidget.builder()
            .id("odin:map").modId("odin").modName("Odin").name("Dungeon Map").category("Dungeons")
            .position(() -> 0, () -> 0, x -> {}, y -> {}).build();
        HudWidget generic = HudWidget.builder()
            .id("cs:sb").modId("customscoreboard").modName("Custom Scoreboard").name("Scoreboard").category("Overlay")
            .position(() -> 0, () -> 0, x -> {}, y -> {}).build();

        assertEquals(FeatureCategory.MINING, FeatureCategory.classify(mining));
        assertEquals(FeatureCategory.DUNGEONS, FeatureCategory.classify(dungeon));
        assertEquals(FeatureCategory.HUD, FeatureCategory.classify(generic));
    }
}
