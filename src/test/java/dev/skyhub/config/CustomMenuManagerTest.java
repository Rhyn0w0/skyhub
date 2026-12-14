package dev.skyhub.config;

import dev.skyhub.model.AdapterHealth;
import dev.skyhub.model.ModEntry;
import dev.skyhub.model.SettingAccess;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.model.SettingType;
import dev.skyhub.ui.SettingTreeBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CustomMenuManagerTest {

    private static SettingEntry setting(String id, String modId, String modName, String cat, String sub, String name) {
        return SettingEntry.builder()
            .id(id)
            .modId(modId)
            .modName(modName)
            .category(cat)
            .subcategory(sub)
            .name(name)
            .type(SettingType.BOOLEAN)
            .access(new SettingAccess() {
                @Override public Object get() { return true; }
                @Override public boolean set(Object v) { return true; }
            })
            .build();
    }

    @Test
    void loadsBundledDefaultLayoutAndRoutesCrossModFeaturesCleanly() {
        CustomMenuLayout layout = CustomMenuManager.defaultLayout();
        assertNotNull(layout);
        assertTrue(layout.hasContent());
        assertEquals("Default", layout.name);
        assertTrue(layout.explicitSections.size() >= 15);

        List<SettingEntry> all = List.of(
            setting("odin:boss:ss", "odin", "Odin", "Boss", "Simon Says", "Block Wrong Clicks"),
            setting("sb:dng:dev", "skyblocker", "Skyblocker", "skyblocker.config.dungeons", "skyblocker.config.dungeons.devices", "Enable Simon Says"),
            setting("odin:boss:term", "odin", "Odin", "Boss", "Terminal Solver", "Enabled"),
            setting("sb:dng:term", "skyblocker", "Skyblocker", "skyblocker.config.dungeons", "skyblocker.config.dungeons.terminals", "Melody"),
            setting("sh:slayer:eman", "skyhanni", "SkyHanni", "Slayer", "Enderman", "Voidgloom Beacon"),
            setting("sb:slayer:eman", "skyblocker", "Skyblocker", "skyblocker.config.slayer", "skyblocker.config.slayer.endermanSlayer", "Yang Glyph"),
            setting("sbo:burrows:g", "sbo", "SBO", "Burrows", "Guesses", "Burrow Guesses"),
            setting("feesh:alerts:sc", "feesh", "Feesh", "Alerts", "", "Alert on Jawbus"),
            setting("so:fish:hs", "skyocean", "SkyOcean", "skyocean.config.fishing", "skyocean.config.fishing.hotspot", "Hotspot Highlight"),
            setting("pc:toast:u", "packcore", "Pack Core", "Toast", "", "Show Update Toast")
        );

        var res = CustomMenuManager.evaluateFull(layout, all, List.of());
        assertTrue(res.unplacedModulePaths().isEmpty(), "Expected 0 unplaced modules, got: " + res.unplacedModulePaths());

        var dungeons = res.sections().stream().filter(s -> s.id().equals("dungeons")).findFirst().orElseThrow();
        assertTrue(dungeons.roots().stream().anyMatch(n -> n.title().equals("Device Solvers") && n.totalSettings() == 2));
        assertTrue(dungeons.roots().stream().anyMatch(n -> n.title().equals("Terminal Solvers & HUD") && n.totalSettings() == 2));

        var slayers = res.sections().stream().filter(s -> s.id().equals("slayers")).findFirst().orElseThrow();
        assertTrue(slayers.roots().stream().anyMatch(n -> n.title().equals("Voidgloom Seraph (Enderman)") && n.totalSettings() == 2));

        var combat = res.sections().stream().filter(s -> s.id().equals("combat_diana")).findFirst().orElseThrow();
        assertTrue(combat.roots().stream().anyMatch(n -> n.title().equals("Diana Burrows & Spade") && n.totalSettings() == 1));

        var fishing = res.sections().stream().filter(s -> s.id().equals("fishing")).findFirst().orElseThrow();
        assertTrue(fishing.roots().stream().anyMatch(n -> n.title().equals("Sea Creatures & Alerts") && n.totalSettings() == 1));
        assertTrue(fishing.roots().stream().anyMatch(n -> n.title().equals("Trophy, Lava & Hotspots") && n.totalSettings() == 1));

        var modSettings = res.sections().stream().filter(s -> s.id().equals("mod_settings")).findFirst().orElseThrow();
        assertTrue(modSettings.dividerAfter());
        assertEquals(1, modSettings.entries().size());
    }

    @Test
    void scansCustomMenusDirWithoutWritingDuplicateTemplateAndSkipsMalformedJson(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("broken.json"), "{ not valid json !!!");
        Files.writeString(tempDir.resolve("valid.jsonc"), """
            // Custom mining focus pack
            {
              "name": "Mining Focus",
              "Mining": [
                "skyhanni.mining",
              ],
            }
            """);

        CustomMenuManager mgr = CustomMenuManager.getInstance();
        mgr.reloadFrom(tempDir);

        // Only valid.jsonc loaded; no auto-copied default template cluttering the folder
        assertEquals(1, mgr.menus().size());
        assertNotNull(mgr.findByFileName("valid.jsonc"));
        assertEquals("Mining Focus", mgr.findByFileName("valid.jsonc").displayName());
    }

    @Test
    void parsesAndEvaluatesExplicitMixedListWithHiddenAndWarnings() {
        String jsonc = """
            // Modpack curated menu using the mixed-list explicit format
            {
              "name": "SkyBlock Enhanced",
              "Dungeons": [
                "skyhanni.dungeons.map",
                "skyblocker.dungeons.score_counter",
                {
                  "Device solvers": [
                    { "SkyHanni Device Solvers": "skyhanni.dungeons.devicesolvers" },
                    "skyblocker.dungeons.device_solvers",
                  ]
                },
                "uninstalledmod.dungeons.foo",
                "skyhanni.dungeons.renamed_old_module",
              ],
              "Hidden": [
                "skyocean.party_finder",
              ],
            }
            """;

        CustomMenuLayout layout = CustomMenuManager.parseLenient(jsonc);
        assertNotNull(layout);
        assertEquals("SkyBlock Enhanced", layout.name);
        assertEquals(1, layout.explicitSections.size());
        assertEquals(List.of("skyocean.party_finder"), layout.hidden);

        List<SettingEntry> all = List.of(
            setting("sh:map:en", "skyhanni", "SkyHanni", "Dungeons", "Map", "Enabled"),
            setting("sb:score:en", "skyblocker", "Skyblocker", "Dungeons", "Score Counter", "Enabled"),
            setting("sh:dev:ss", "skyhanni", "SkyHanni", "Dungeons", "Device Solvers", "Simon Says"),
            setting("sh:dev:aa", "skyhanni", "SkyHanni", "Dungeons", "Device Solvers", "Arrow Align"),
            setting("sb:dev:ss", "skyblocker", "Skyblocker", "Dungeons", "Device Solvers", "Simon Says"),
            setting("so:pf:en", "skyocean", "SkyOcean", "Party Finder", "", "Enabled"),
            setting("odin:term:en", "odin", "Odin", "Dungeons", "Terminals", "Enabled")
        );

        ModEntry healthySh = new ModEntry("skyhanni", "SkyHanni", "9.6");
        healthySh.setAdapterStatus("SkyHanni", AdapterHealth.HEALTHY, "OK");
        healthySh.setSettingCount(3);

        ModEntry failedMod = new ModEntry("brokenmod", "BrokenMod", "1.0");
        failedMod.addAdapterError("BrokenAdapter failed (NoSuchMethodError)");
        failedMod.setAdapterStatus("BrokenAdapter (fallback)", AdapterHealth.FALLBACK_ONLY, "Adapter disabled safely");

        var res = CustomMenuManager.evaluateFull(layout, all, List.of(healthySh, failedMod));

        assertEquals(Set.of("so:pf:en"), res.hiddenSettingIds());
        assertEquals(List.of("skyhanni.dungeons.renamed_old_module"), res.stalePaths());
        assertEquals(List.of("odin.dungeons.terminals"), res.unplacedModulePaths());
        assertEquals(1, res.adapterIssueCount());
        assertTrue(res.hasWarnings());
        assertEquals(2, res.sections().size());

        var dungeons = res.sections().get(0);
        assertEquals("Dungeons", dungeons.title());
        assertTrue(dungeons.dividerAfter());
        assertEquals(5, dungeons.entries().size());
        assertEquals(3, dungeons.roots().size());
        assertEquals("Map", dungeons.roots().get(0).title());
        assertEquals("Score Counter", dungeons.roots().get(1).title());

        var devSolvers = dungeons.roots().get(2);
        assertEquals("Device solvers", devSolvers.title());
        var devChildren = List.copyOf(devSolvers.children().values());
        assertEquals(2, devChildren.size());
        assertEquals("SkyHanni Device Solvers", devChildren.get(0).title());
        assertEquals(2, devChildren.get(0).totalSettings());
        assertEquals("Device Solvers", devChildren.get(1).title());

        var warnings = res.sections().get(1);
        assertTrue(warnings.isWarnings());
        assertEquals("Warnings", warnings.title());
        assertEquals(3, warnings.sidebarCount());

        var warnRows = SettingTreeBuilder.flatten(warnings.roots(), Set.of(), true);
        assertTrue(warnRows.stream().anyMatch(r -> r instanceof SettingTreeBuilder.NoticeItemRow nr
            && nr.notice().title().contains("BrokenMod")));
        assertTrue(warnRows.stream().anyMatch(r -> r instanceof SettingTreeBuilder.NoticeItemRow nr
            && nr.notice().title().equals("skyhanni.dungeons.renamed_old_module")));
        assertTrue(warnRows.stream().anyMatch(r -> r instanceof SettingTreeBuilder.SettingItemRow sr
            && sr.entry().id().equals("odin:term:en")));
    }

    @Test
    void explicitMenuHidesWarningsWhenEverythingIsPlacedOrHiddenAndHealthy() {
        String jsonc = """
            {
              "Dungeons": [
                "skyhanni.dungeons",
              ],
              "Dungeons.Device Solvers": [
                "skyhanni.dungeons.device_solvers",
              ],
              "Hidden": [
                "skyhanni.dungeons.party_finder",
              ]
            }
            """;

        CustomMenuLayout layout = CustomMenuManager.parseLenient(jsonc);
        assertNotNull(layout);

        List<SettingEntry> all = List.of(
            setting("sh:map", "skyhanni", "SkyHanni", "Dungeons", "Map", "Enabled"),
            setting("sh:dev", "skyhanni", "SkyHanni", "Dungeons", "Device Solvers", "Simon Says"),
            setting("sh:pf", "skyhanni", "SkyHanni", "Dungeons", "Party Finder", "Enabled")
        );

        var res = CustomMenuManager.evaluateFull(layout, all, List.of());
        assertFalse(res.hasWarnings());
        assertEquals(1, res.sections().size());
        assertEquals(Set.of("sh:pf"), res.hiddenSettingIds());

        var dungeons = res.sections().get(0);
        assertEquals(2, dungeons.entries().size());
        assertTrue(dungeons.roots().stream().anyMatch(n -> n.title().equals("Device Solvers") && n.totalSettings() == 1));
        assertTrue(dungeons.roots().stream().anyMatch(n -> n.title().equals("Map") && n.totalSettings() == 1));
    }

    @Test
    void dotStarUnwrapsInlinePreservesExactJsonOrderAndBeatsShallowerPrefix() {
        String jsonc = """
            {
              "Dungeons": [
                "skyhanni.dungeons",
                {
                  "Device Solvers": [
                    "skyhanni.dungeons.device_solvers.*",
                    { "Skyblocker Devices": "skyblocker.dungeons.device_solvers" },
                    "odin.dungeons.simon_says.block_wrong_clicks",
                  ]
                },
                "skyblocker.dungeons.score_counter.*",
              ],
              "Hidden": [
                "skyhanni.dungeons.device_solvers.lights",
              ],
            }
            """;

        CustomMenuLayout layout = CustomMenuManager.parseLenient(jsonc);
        assertNotNull(layout);

        List<SettingEntry> all = List.of(
            setting("sh:map", "skyhanni", "SkyHanni", "Dungeons", "Map", "Enabled"),
            setting("sh:ss", "skyhanni", "SkyHanni", "Dungeons", "Device Solvers", "Simon Says"),
            setting("sh:aa", "skyhanni", "SkyHanni", "Dungeons", "Device Solvers", "Arrow Align"),
            setting("sh:lights", "skyhanni", "SkyHanni", "Dungeons", "Device Solvers", "Lights"),
            setting("sb:ss", "skyblocker", "Skyblocker", "Dungeons", "Device Solvers", "Enable Simon Says"),
            setting("odin:bwc", "odin", "Odin", "Dungeons", "Simon Says", "Block Wrong Clicks"),
            setting("sb:score", "skyblocker", "Skyblocker", "Dungeons", "Score Counter", "Show Score")
        );

        var res = CustomMenuManager.evaluateFull(layout, all, List.of());
        assertFalse(res.hasWarnings());
        assertEquals(Set.of("sh:lights"), res.hiddenSettingIds());

        var dungeons = res.sections().get(0);
        var flat = SettingTreeBuilder.flatten(dungeons.roots(), Set.of(), true);
        assertEquals(9, flat.size());

        assertEquals("Map", assertInstanceOf(SettingTreeBuilder.SectionHeaderRow.class, flat.get(0)).node().title());
        assertEquals("Device Solvers", assertInstanceOf(SettingTreeBuilder.SectionHeaderRow.class, flat.get(2)).node().title());

        var sh1 = assertInstanceOf(SettingTreeBuilder.SettingItemRow.class, flat.get(3));
        assertEquals("sh:ss", sh1.entry().id());
        assertEquals(1, sh1.depth());
        assertTrue(sh1.firstInGroup());
        assertFalse(sh1.lastInGroup());

        var sh2 = assertInstanceOf(SettingTreeBuilder.SettingItemRow.class, flat.get(4));
        assertEquals("sh:aa", sh2.entry().id());
        assertEquals(1, sh2.depth());
        assertFalse(sh2.firstInGroup());
        assertTrue(sh2.lastInGroup());

        var sbHdr = assertInstanceOf(SettingTreeBuilder.SectionHeaderRow.class, flat.get(5));
        assertEquals("Skyblocker Devices", sbHdr.node().title());
        assertEquals(1, sbHdr.depth());

        var sbItem = assertInstanceOf(SettingTreeBuilder.SettingItemRow.class, flat.get(6));
        assertEquals("sb:ss", sbItem.entry().id());
        assertEquals(2, sbItem.depth());

        var odinItem = assertInstanceOf(SettingTreeBuilder.SettingItemRow.class, flat.get(7));
        assertEquals("odin:bwc", odinItem.entry().id());
        assertEquals(1, odinItem.depth());
        assertTrue(odinItem.firstInGroup());
        assertTrue(odinItem.lastInGroup());

        var topInline = assertInstanceOf(SettingTreeBuilder.SettingItemRow.class, flat.get(8));
        assertEquals("sb:score", topInline.entry().id());
        assertEquals(0, topInline.depth());
    }

    @Test
    void shadowedValidPathDoesNotProduceFalseStaleWarning() {
        String jsonc = """
            {
              "Dungeons": [
                "skyhanni.dungeons.map",
              ],
              "Hidden": [
                "skyhanni.dungeons.map",
              ],
            }
            """;

        CustomMenuLayout layout = CustomMenuManager.parseLenient(jsonc);
        List<SettingEntry> all = List.of(
            setting("sh:map:en", "skyhanni", "SkyHanni", "Dungeons", "Map", "Enabled")
        );

        var res = CustomMenuManager.evaluateFull(layout, all, List.of());
        assertEquals(Set.of("sh:map:en"), res.hiddenSettingIds());
        assertTrue(res.stalePaths().isEmpty());
        assertFalse(res.hasWarnings());
    }

    @Test
    void sectionsWithMatchingNormalizedNamesCombineIntoOneTab() {
        String jsonc = """
            {
              "Party Finder": [ "skyhanni.dungeons.map" ],
              "Party-Finder": [ "skyblocker.dungeons.score_counter" ]
            }
            """;

        CustomMenuLayout layout = CustomMenuManager.parseLenient(jsonc);
        assertNotNull(layout);
        assertEquals(1, layout.explicitSections.size());
        assertEquals("party_finder", layout.explicitSections.get(0).id);
        assertEquals("Party Finder", layout.explicitSections.get(0).title);
        assertEquals(2, layout.explicitSections.get(0).items.size());
    }

    @Test
    void starterMenuEmitsEachModulePathOnceEvenWhenSettingsClassifyDifferently() {
        List<SettingEntry> all = List.of(
            setting("sh:misc:1", "skyhanni", "SkyHanni", "Misc", "Helpers", "Dungeon Map Helper"),
            setting("sh:misc:2", "skyhanni", "SkyHanni", "Misc", "Helpers", "Bazaar Price Helper"),
            setting("sh:misc:3", "skyhanni", "SkyHanni", "Misc", "Helpers", "Dungeon Score Helper")
        );

        String generated = CustomMenuManager.buildStarterExplicitMenuJson("Pack", all);
        int first = generated.indexOf("skyhanni.misc.helpers");
        int last = generated.lastIndexOf("skyhanni.misc.helpers");
        assertTrue(first > 0);
        assertEquals(first, last);

        CustomMenuLayout parsed = CustomMenuManager.parseLenient(generated);
        var res = CustomMenuManager.evaluateFull(parsed, all, List.of());
        assertFalse(res.hasWarnings());
        assertTrue(res.stalePaths().isEmpty());
    }

    @Test
    void skipsLegacyRuleBasedMenusOnUpgradeWithoutDeletingFile(@TempDir Path tempDir) throws Exception {
        String legacyJson = """
            {
              "name": "Default By Feature",
              "catchAllSectionId": "general",
              "sections": [
                {
                  "id": "dungeons",
                  "title": "Dungeons",
                  "match": { "featureTypes": ["DUNGEONS"] }
                }
              ]
            }
            """;
        Path legacyFile = tempDir.resolve("default-by-type.json");
        Files.writeString(legacyFile, legacyJson);
        Files.writeString(tempDir.resolve("new-pack.jsonc"), """
            {
              "name": "New Pack",
              "Dungeons": [ "skyhanni.dungeon" ]
            }
            """);

        assertTrue(CustomMenuManager.isLegacyRuleLayoutJson(legacyJson));
        assertNull(CustomMenuManager.parseLenient(legacyJson));

        CustomMenuManager mgr = CustomMenuManager.getInstance();
        mgr.reloadFrom(tempDir);

        // Legacy file is skipped (falls back to Default if previously selected) AND preserved on disk
        assertTrue(Files.exists(legacyFile));
        assertNull(mgr.findByFileName("default-by-type.json"));
        assertEquals(1, mgr.menus().size());
        assertNotNull(mgr.findByFileName("new-pack.jsonc"));
    }
}
