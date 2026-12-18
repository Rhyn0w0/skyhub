package dev.skyhub.registry;

import dev.skyhub.registry.FuzzySearchIndex.FilterOptions;
import dev.skyhub.registry.HudSearchIndex.Surface;
import dev.uniconfig.api.HudWidget;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HudSearchIndexTest {
    private static HudWidget widget(String mod, String name) {
        return HudWidget.builder().id(mod + ":" + name).modId(mod).modName(mod).name(name)
            .position(() -> 0, () -> 0, x -> {}, y -> {}).build();
    }

    private final HudWidget stella = widget("stella", "Pet Display");
    private final HudWidget skyblocker = widget("skyblocker", "Pet");
    private final HudWidget skyhanni = widget("skyhanni", "General Pet Display — Position");
    private final HudWidget perk = widget("skyhanni", "Mushroom Pet Perk — Position");
    private final HudWidget timer = widget("odin", "Dungeon Timer");
    private final HudSearchIndex index = new HudSearchIndex(List.of(perk, skyhanni, skyblocker, stella, timer));

    @Test
    void acceptsCamelCaseModNamesAndRejectsPunctuationOnlySearches() {
        var pet = HudWidget.builder().id("skyhanni:pet").modId("skyhanni").modName("SkyHanni")
            .name("Pet Display").position(() -> 0, () -> 0, x -> {}, y -> {}).build();
        var library = new HudSearchIndex(List.of(pet, timer));
        for (Surface surface : Surface.values()) {
            for (String query : List.of("SkyHanni pet hud", "skyhanni pet hud", "@SkyHanni pet hud")) {
                assertEquals(List.of(pet), library.search(new FilterOptions(query, null), surface), query);
            }
            for (String query : List.of(".", "-", "@odin ---")) {
                assertTrue(library.search(new FilterOptions(query, null), surface).isEmpty(), query);
            }
        }
        assertEquals(List.of(timer), library.search(new FilterOptions("@odin", null), Surface.EDITOR));
    }

    @Test
    void keepsResultsWhileTypingAHudSuffix() {
        for (String query : List.of("pet h", "pet hu", "pet hud")) {
            assertEquals(stella, index.search(new FilterOptions(query, null), Surface.HUB).getFirst());
        }
    }

    @Test
    void editorFiltersShortAndLiteralTerms() {
        var xp = widget("odin", "SkillXP");
        var map = widget("odin", "DungeonMap");
        var melody = widget("odin", "Melody Overlay");
        var library = new HudSearchIndex(List.of(xp, map, melody));
        for (String query : List.of("me", "overlay", "mel")) {
            assertEquals(List.of(melody), library.search(new FilterOptions(query, null), Surface.EDITOR), query);
        }
        assertEquals(List.of(xp), library.search(new FilterOptions("xp", null), Surface.EDITOR));
        assertEquals(List.of(map), library.search(new FilterOptions("maps", null), Surface.EDITOR));
        for (String query : List.of("a", "my", "on", "@", "show", "the")) {
            assertTrue(library.search(new FilterOptions(query, null), Surface.EDITOR).size() < 3, query);
        }
    }

    @Test
    void broadQueriesKeepSettingsAccessibleAtPackScale() {
        var widgets = java.util.stream.IntStream.range(0, 335).mapToObj(i -> widget("odin", "Overlay " + i)).toList();
        var library = new HudSearchIndex(widgets);
        for (String query : List.of("hud", "show hud", "widget", "overlay")) {
            var matches = library.search(new FilterOptions(query, null), Surface.HUB);
            assertEquals(3, matches.size());
            assertFalse(HudSearchIndex.prefersHud(query, matches.getFirst()));
        }
        assertFalse(HudSearchIndex.prefersHud("pet", skyblocker));
        assertFalse(HudSearchIndex.prefersHud("display", stella));
    }

    @Test
    void matchesExactScopedNamesPossessivesAndThirdPartyPetWidgets() {
        var fps = widget("skyblock_enhancements", "FPS HUD");
        var display = widget("skyblock_enhancements", "FPS Display");
        var tracker = widget("odin", "Pet Tracker");
        var jacob = widget("odin", "Jacob Contest");
        var library = new HudSearchIndex(List.of(display, fps, tracker, jacob));
        for (Surface surface : Surface.values()) {
            assertEquals(fps, library.search(new FilterOptions("@skyblock_enhancements fps hud", null), surface).getFirst());
            assertEquals(List.of(tracker), library.search(new FilterOptions("pet hud", null), surface));
            assertEquals(List.of(jacob), library.search(new FilterOptions("Jacob’s contest", null), surface));
        }
    }

    @Test
    void indexingAndSearchingDoNotReadWidgetState() {
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var widget = HudWidget.builder().id("test").modId("odin").modName("Odin").name("Timer")
            .enabled(() -> reads.incrementAndGet() > 0, null)
            .position(reads::incrementAndGet, reads::incrementAndGet, x -> {}, y -> {})
            .size(reads::incrementAndGet, reads::incrementAndGet).scale(reads::incrementAndGet, null).build();
        var library = new HudSearchIndex(List.of(widget));
        assertEquals(List.of(widget), library.search(new FilterOptions("timer", null), Surface.HUB));
        assertEquals(0, reads.get());
    }

    @Test
    void findsActivePetDisplaysWithoutUnrelatedPerks() {
        for (String query : List.of("pet hud", "pet overlay", "pet level", "active pet name and level",
            "my equipped pet’s lvl", "the little pet hud that says the active pets name and level")) {
            for (Surface surface : Surface.values()) {
                var matches = index.search(new FilterOptions(query, null), surface);
                assertEquals(stella, matches.getFirst(), query);
                boolean includePerk = surface == Surface.EDITOR && (query.equals("pet hud") || query.equals("pet overlay"));
                var expected = includePerk ? Set.of(stella, skyblocker, skyhanni, perk) : Set.of(stella, skyblocker, skyhanni);
                assertEquals(expected, Set.copyOf(matches), query);
            }
        }
    }

    @Test
    void specificHudRequestsComeFirstButBroadCategorySearchesKeepTheirSettingsFirst() {
        assertTrue(HudSearchIndex.prefersHud("pet hud", stella));
        assertTrue(HudSearchIndex.prefersHud("dungeon timer", timer));
        assertFalse(HudSearchIndex.prefersHud("@odin dungeon", timer));
    }

    @Test
    void respectsModScopeAliasesAndDisabledMods() {
        assertEquals(List.of(skyhanni), index.search(new FilterOptions("@sh pet hud", null), Surface.HUB));
        assertEquals(List.of(stella), index.search(new FilterOptions("pet hud", "stella"), Surface.HUB));
        assertTrue(index.search(new FilterOptions("@sh pet hud", "stella"), Surface.HUB).isEmpty());
        assertFalse(index.search(new FilterOptions("pet hud", null, id -> !id.equals("stella"), Set.of()), Surface.HUB).contains(stella));
    }

    @Test
    void supportsOtherWidgetsAndRequiresEveryMeaningfulTerm() {
        for (String query : List.of("timer overlay", "dungeon widget", "odin tiemr", "hud timer dungeon")) {
            assertEquals(List.of(timer), index.search(new FilterOptions(query, null), Surface.HUB), query);
        }
        assertTrue(index.search(new FilterOptions("dungeon pet hud", null), Surface.HUB).isEmpty());
        assertTrue(index.search(new FilterOptions("odin", null), Surface.HUB).isEmpty());
        assertTrue(index.search(new FilterOptions("the", null), Surface.HUB).isEmpty());
    }

    @Test
    void limitsSuggestionsButKeepsTheFullEditorLibraryAndSupportsDeepLinks() {
        assertEquals(3, index.search(new FilterOptions("pet", null), Surface.HUB).size());
        assertEquals(4, index.search(new FilterOptions("pet", null), Surface.EDITOR).size());
        assertEquals(3, index.search(new FilterOptions("hud", null), Surface.HUB).size());
        for (var widget : List.of(stella, skyblocker, skyhanni, perk, timer)) {
            assertTrue(index.search(new FilterOptions(widget.name(), widget.modId()), Surface.EDITOR).contains(widget));
        }
    }
}
