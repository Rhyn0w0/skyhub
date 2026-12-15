package dev.skyhub.registry;

import dev.skyhub.model.HudWidget;
import dev.skyhub.registry.FuzzySearchIndex.FilterOptions;
import dev.skyhub.registry.HudSearchIndex.Surface;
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
    void findsActivePetDisplaysWithoutUnrelatedPerks() {
        for (String query : List.of("pet hud", "pet overlay", "pet level", "active pet name and level",
            "my equipped pet’s lvl", "the little pet hud that says the active pets name and level")) {
            for (Surface surface : Surface.values()) {
                var matches = index.search(new FilterOptions(query, null), surface);
                assertEquals(stella, matches.getFirst(), query);
                assertEquals(Set.of(stella, skyblocker, skyhanni), Set.copyOf(matches), query);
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
        assertEquals(5, index.search(new FilterOptions("hud", null), Surface.HUB).size());
        for (var widget : List.of(stella, skyblocker, skyhanni, perk, timer)) {
            assertTrue(index.search(new FilterOptions(widget.name(), widget.modId()), Surface.EDITOR).contains(widget));
        }
    }
}
