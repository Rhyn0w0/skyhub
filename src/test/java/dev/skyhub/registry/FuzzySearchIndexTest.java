package dev.skyhub.registry;

import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class FuzzySearchIndexTest {

    private static SettingEntry boolSetting(String modId, String modName, String cat, String name, String desc, boolean initial) {
        return boolSetting(modId, modName, cat, "", name, desc, initial);
    }

    private static SettingEntry boolSetting(String modId, String modName, String cat, String subcategory, String name, String desc, boolean initial) {
        AtomicBoolean state = new AtomicBoolean(initial);
        return SettingEntry.builder()
            .id(modId + ":" + cat + ":" + name)
            .modId(modId)
            .modName(modName)
            .category(cat)
            .subcategory(subcategory)
            .name(name)
            .description(desc)
            .type(SettingType.BOOLEAN)
            .access(new SettingAccess() {
                @Override public Object get() { return state.get(); }
                @Override public boolean set(Object v) { state.set(Boolean.TRUE.equals(v)); return true; }
                @Override public Object defaultValue() { return false; }
            })
            .build();
    }

    @Test
    void broadAndSpecificSearchesPrioritizeDifferentControls() {
        var toggle = boolSetting("skyhanni", "SkyHanni", "Dungeon", "Trinity Helper", "Enabled", "", false);
        var color = boolSetting("skyhanni", "SkyHanni", "Dungeon", "Trinity Helper", "Color", "", true);
        var partial = boolSetting("odin", "Odin", "Other", "Trinity Helper Overlay", "", true);
        var index = new FuzzySearchIndex(List.of(color, partial, toggle));
        for (String query : List.of("trinity helper", "sh trinity helper", "dungeons")) {
            assertEquals(toggle, index.search(new FuzzySearchIndex.FilterOptions(query, null)).getFirst(), query);
        }
        assertEquals(List.of(color), index.search(new FuzzySearchIndex.FilterOptions("trinity color", null)));
    }

    @Test
    void searchingDoesNotReadLiveSettings() {
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var entry = SettingEntry.builder().id("test").modId("odin").modName("Odin").name("Solver")
            .type(SettingType.BOOLEAN).access(new SettingAccess() {
                @Override public Object get() { reads.incrementAndGet(); return false; }
                @Override public boolean set(Object value) { return false; }
            }).build();
        assertEquals(List.of(entry), FuzzySearchIndex.filter(List.of(entry), new FuzzySearchIndex.FilterOptions("solver", null)));
        assertEquals(0, reads.get());
    }

    @Test
    void directMatchesBeatShallowDescriptionAndFuzzyHits() {
        var mention = boolSetting("odin", "Odin", "Dungeon", "Hints", "Terminal helper", true);
        var fuzzy = boolSetting("odin", "Odin", "Dungeon", "Termxnal", "", true);
        var direct = boolSetting("odin", "Odin", "Dungeon", "Puzzles > Solver", "Terminal", "", false);
        var index = new FuzzySearchIndex(List.of(mention, fuzzy, direct));

        assertEquals(direct, index.search(new FuzzySearchIndex.FilterOptions("terminal", null)).getFirst());
    }

    @Test
    void acceptsCommonTyposAndAbbreviationsWithoutDroppingOtherTerms() {
        var solver = boolSetting("odin", "Odin", "Dungeon", "Terminal Solver", "", false);
        var index = new FuzzySearchIndex(List.of(solver));
        for (String query : List.of("terimnal", "termnal", "termxnal", "terminall", "TS", "odin terimnal")) {
            assertEquals(List.of(solver), index.search(new FuzzySearchIndex.FilterOptions(query, null)), query);
        }
        assertTrue(index.search(new FuzzySearchIndex.FilterOptions("terimnal garden", null)).isEmpty());
    }

    @Test
    void keepsPunctuationInsideModFiltersAndRecognizesShortPlurals() {
        var map = boolSetting("ping-offset-miner", "POM", "Dungeon", "Dungeon Map", "", true);
        var other = boolSetting("ping", "Ping", "Offset Miner", "Maps", "", true);
        var index = new FuzzySearchIndex(List.of(map, other));
        assertEquals(List.of(map), index.search(new FuzzySearchIndex.FilterOptions("@ping-offset-miner maps", null)));
        assertEquals(List.of(map), index.search(new FuzzySearchIndex.FilterOptions("@ping-offset-miner", null)));
    }

    @Test
    void camelCaseModPrefixPreservesExactTitleRanking() {
        var exact = boolSetting("skyhanni", "SkyHanni", "Dungeon", "Secrets > Display", "DungeonTimer", "", false);
        var partial = boolSetting("skyhanni", "SkyHanni", "Dungeon", "Dungeon Timer Color", "", true);
        var index = new FuzzySearchIndex(List.of(partial, exact));
        for (String query : List.of("SkyHanni Dungeon Timer", "skyhanni DungeonTimer", "@sh dungeon timer")) {
            assertEquals(exact, index.search(new FuzzySearchIndex.FilterOptions(query, null)).getFirst(), query);
        }
        assertTrue(FuzzySearchIndex.titleMatches("DungeonTimer", "dungeon timer"));
    }

    @Test
    void camelCaseTitlesBeatShallowPartialMatches() {
        var exact = boolSetting("odin", "Odin", "Dungeon", "Secrets > Display", "SecretWaypoints", "", true);
        var partial = boolSetting("odin", "Odin", "Dungeon", "Secret Waypoints Color", "", true);
        assertEquals(List.of(exact, partial), FuzzySearchIndex.filter(List.of(partial, exact),
            new FuzzySearchIndex.FilterOptions("SecretWaypoints", null)));
    }

    @Test
    void matchesTechnicalNamesAndPaths() {
        var entry = boolSetting("odin", "Odin", "Dungeon", "SecretWaypoints", "", false);
        var index = new FuzzySearchIndex(List.of(entry));
        for (String query : List.of("secret_waypoints", "SecretWaypoints", "dungeon.secret-waypoints", "waypoints secret")) {
            assertEquals(List.of(entry), index.search(new FuzzySearchIndex.FilterOptions(query, null)), query);
        }
    }

    @Test
    void modFilterIsExplicitAndRespectsScopeAndEnabledMods() {
        var sh = boolSetting("skyhanni", "SkyHanni", "Garden", "Farm", "", false);
        var other = boolSetting("odin", "Odin", "Garden", "SkyHanni Farm", "", false);
        var index = new FuzzySearchIndex(List.of(sh, other));
        assertEquals(List.of(sh), index.search(new FuzzySearchIndex.FilterOptions("@sh farm", null)));
        assertEquals(List.of(sh), index.search(new FuzzySearchIndex.FilterOptions("farm @SkyHanni", null)));
        assertTrue(index.search(new FuzzySearchIndex.FilterOptions("@sh", "odin")).isEmpty());
        assertTrue(index.search(new FuzzySearchIndex.FilterOptions("@sh", null, id -> false, Set.of())).isEmpty());
    }

    @Test
    void ranksShallowerResultsAndModuleTogglesBeforeIndividualSettings() {
        var category = boolSetting("odin", "Odin", "Dungeon", "Overview", "", true);
        var section = boolSetting("odin", "Odin", "Dungeon", "Puzzles", "Hints", "", true);
        var module = boolSetting("odin", "Odin", "Dungeon", "Puzzles > Solver", "Solver (Module)", "", true);
        var exact = boolSetting("odin", "Odin", "Dungeon", "Puzzles > Solver", "Dungeon", "", true);
        var partial = boolSetting("odin", "Odin", "Dungeon", "Puzzles > Solver", "Dungeon Map", "", true);

        var results = FuzzySearchIndex.filter(List.of(partial, exact, module, section, category),
            new FuzzySearchIndex.FilterOptions("dungeon", null));

        assertEquals(List.of(exact, category, section, module, partial), results);
    }

    @Test
    void ignoresLettersScatteredAcrossUnrelatedSettings() {
        var unrelated = boolSetting("skyhanni", "SkyHanni", "Timers and reminders", "Track event rewards monthly", "", true);
        var terminal = boolSetting("odin", "Odin", "Dungeons", "Terminal Solver", "", false);
        var results = FuzzySearchIndex.filter(List.of(unrelated, terminal), new FuzzySearchIndex.FilterOptions("term", null));
        assertEquals(List.of(terminal), results);
    }

    @Test
    void ranksExactAndMultiTokenModQueriesFirst() {
        List<SettingEntry> entries = List.of(
            boolSetting("skyhanni", "SkyHanni", "Garden", "Farming Fortune Display", "Shows farming fortune HUD", true),
            boolSetting("odin", "Odin", "Dungeons", "Terminal Solver", "Solves Floor 7 terminals", true),
            boolSetting("skyblocker", "Skyblocker", "Dungeons", "Livid Solver", "Highlights real Livid", false),
            boolSetting("skyocean", "SkyOcean", "Fishing", "Sea Creature Tracker", "Tracks catches", true)
        );

        var res = FuzzySearchIndex.filter(entries, new FuzzySearchIndex.FilterOptions("odin term", null));
        assertEquals(1, res.size());
        assertEquals("Terminal Solver", res.getFirst().name());

        // Short alias search ("sh farm")
        var shRes = FuzzySearchIndex.filter(entries, new FuzzySearchIndex.FilterOptions("sh farm", null));
        assertEquals(1, shRes.size());
        assertEquals("Farming Fortune Display", shRes.getFirst().name());
    }

    @Test
    void supportsModFilter() {
        List<SettingEntry> entries = List.of(
            boolSetting("skyblocker", "Skyblocker", "Dungeons", "Livid Solver", "", false),
            boolSetting("skyblocker", "Skyblocker", "Dungeons", "Secret Waypoints", "", true),
            boolSetting("odin", "Odin", "Dungeons", "Terminal Solver", "", true)
        );

        var sbOnly = FuzzySearchIndex.filter(entries, new FuzzySearchIndex.FilterOptions("", "skyblocker"));
        assertEquals(2, sbOnly.size());

        var sbQuery = FuzzySearchIndex.filter(entries, new FuzzySearchIndex.FilterOptions("secret", "skyblocker"));
        assertEquals(1, sbQuery.size());
        assertEquals("Secret Waypoints", sbQuery.getFirst().name());
    }

    @Test
    void matchesFuzzySubsequence() {
        List<SettingEntry> entries = List.of(
            boolSetting("skyhanni", "SkyHanni", "Mining", "Powder Tracker", "Tracks gemstone powder", true)
        );
        var res = FuzzySearchIndex.filter(entries, new FuzzySearchIndex.FilterOptions("pwdr", null));
        assertEquals(1, res.size());
    }

    @Test
    void avoidsLooseSubsequenceNoiseOnMultiTokenQueries() {
        List<SettingEntry> entries = List.of(
            boolSetting("feesh", "Feesh", "Economy", "Auction prices API", "Select auction API source", true),
            boolSetting("skyhanni", "SkyHanni", "Farming", "Medal Prices", "Shows Jacob auction medal value", true)
        );
        var res = FuzzySearchIndex.filter(entries, new FuzzySearchIndex.FilterOptions("auction prices api", null));
        assertEquals(1, res.size());
        assertEquals("Auction prices API", res.getFirst().name());
    }

    @Test
    void excludesDisabledModsAndIncludesEnabledThirdPartyMods() {
        List<SettingEntry> entries = List.of(
            boolSetting("my_new_mod", "My New Mod", "General", "Auto Fish", "Custom third-party mod", true),
            boolSetting("sodium", "Sodium", "Video", "VSync", "Video sync", true),
            boolSetting("skyhanni", "SkyHanni", "Garden", "Pest Helper", "", true)
        );

        Set<String> enabled = Set.of("my_new_mod", "skyhanni");
        var res = FuzzySearchIndex.filter(entries, new FuzzySearchIndex.FilterOptions("", null, enabled::contains, Set.of()));
        assertEquals(2, res.size());
        assertTrue(res.stream().anyMatch(e -> e.modId().equals("my_new_mod")));
        assertTrue(res.stream().noneMatch(e -> e.modId().equals("sodium")));
    }

    @Test
    void ranksFavoritedModsAheadOfEqualMatches() {
        List<SettingEntry> entries = List.of(
            boolSetting("skyhanni", "SkyHanni", "Dungeons", "Terminal Solver", "", true),
            boolSetting("my_new_mod", "My New Mod", "Dungeons", "Terminal Solver", "", true)
        );

        var res = FuzzySearchIndex.filter(entries, new FuzzySearchIndex.FilterOptions("terminal solver", null, id -> true, Set.of("my_new_mod")));
        assertEquals(2, res.size());
        assertEquals("my_new_mod", res.getFirst().modId());

        var emptyQueryRes = FuzzySearchIndex.filter(entries, new FuzzySearchIndex.FilterOptions("", null, id -> true, Set.of("my_new_mod")));
        assertEquals("my_new_mod", emptyQueryRes.getFirst().modId());
    }
}
