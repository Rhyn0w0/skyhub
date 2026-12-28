package dev.skyhub.config;

import dev.skyhub.ui.SettingTreeBuilder;
import dev.uniconfig.api.AdapterHealth;
import dev.uniconfig.api.ConfigModule;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.ModEntry;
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

        var chatSocial = res.sections().stream().filter(s -> s.id().equals("chat_social")).findFirst().orElseThrow();
        assertTrue(chatSocial.dividerAfter());

        var dev = res.sections().stream().filter(s -> s.id().equals("dev")).findFirst().orElseThrow();
        assertEquals(1, dev.entries().size());
        assertEquals("dev", res.sections().getLast().id());
        assertEquals("mod_settings", res.sections().get(res.sections().size() - 2).id());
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

        ModEntry fallbackOnlyMod = new ModEntry("btrbz", "BtrBz", "1.0");
        fallbackOnlyMod.setAdapterStatus("ModMenu / Native", AdapterHealth.FALLBACK_ONLY, "Native screen");

        var res = CustomMenuManager.evaluateFull(layout, all, List.of(healthySh, failedMod, fallbackOnlyMod));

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
    void devOnlySectionMergesWarningsInDebugAndIsHiddenInProd() {
        String jsonc = """
            {
              "Dungeons": [ "skyhanni.dungeons.map" ],
              "Dev": [
                {
                  "_devOnly": true,
                  "Debug": [ "skyhanni.dev.debug" ]
                }
              ]
            }
            """;

        CustomMenuLayout layout = CustomMenuManager.parseLenient(jsonc);
        assertNotNull(layout);
        assertEquals(2, layout.explicitSections.size());
        assertTrue(layout.explicitSections.get(1).devOnly);

        List<SettingEntry> all = List.of(
            setting("sh:map", "skyhanni", "SkyHanni", "Dungeons", "Map", "Enabled"),
            setting("sh:dbg", "skyhanni", "SkyHanni", "Dev", "Debug", "Enabled"),
            setting("odin:unplaced", "odin", "Odin", "Dungeons", "Terminals", "Enabled")
        );

        // Debug launch: Dev section is present and absorbs Warnings (no separate Warnings tab)
        var debugRes = CustomMenuManager.evaluateFull(layout, all, List.of(), true);
        assertEquals(2, debugRes.sections().size());
        var devSec = debugRes.sections().get(1);
        assertEquals("Dev", devSec.title());
        assertTrue(devSec.isWarnings());
        assertTrue(devSec.roots().stream().anyMatch(r -> r.title().equals("Unplaced Modules")));
        assertTrue(devSec.roots().stream().anyMatch(r -> r.title().equals("Debug")));

        // Prod launch: Dev section and Warnings are both hidden
        var prodRes = CustomMenuManager.evaluateFull(layout, all, List.of(), false);
        assertEquals(1, prodRes.sections().size());
        assertEquals("Dungeons", prodRes.sections().get(0).title());
        assertFalse(prodRes.hasWarnings());
    }

    @Test
    void parsesAndEvaluatesConfigurableModulesWithLinkedHudsAndBidirectionalLookup() {
        String jsonc = """
            {
              "name": "Module Test",
              "Dungeons": [
                {
                  "Dungeon Map": {
                    "_description": "Combined dungeon map settings and overlay",
                    "_color": "#38BDF8",
                    "_settings": [
                      "odin.dungeon.dungeon_map",
                      "odin.dungeon.map_info"
                    ],
                    "_hud": "odin:hud:dungeon_map",
                    "_toggle": "odin.dungeon.dungeon_map.dungeon_map_module"
                  }
                },
                {
                  "Score Overlay Only": {
                    "_module": true,
                    "_hud": "skyblocker:hud:score_hud"
                  }
                },
                "odin.boss.simon_says"
              ]
            }
            """;

        CustomMenuLayout layout = CustomMenuManager.parseLenient(jsonc);
        assertNotNull(layout);

        SettingEntry mapToggle = setting("odin:map:toggle", "odin", "Odin", "Dungeon", "Dungeon Map", "Dungeon Map (Module)");
        SettingEntry mapScale = setting("odin:map:scale", "odin", "Odin", "Dungeon", "Dungeon Map", "Show Boss");
        SettingEntry mapInfo = setting("odin:info:en", "odin", "Odin", "Dungeon", "Map Info", "Show Score");
        SettingEntry simonToggle = setting("odin:simon:en", "odin", "Odin", "Boss", "Simon Says", "Enabled");

        HudWidget mapHud = HudWidget.builder()
            .id("odin:hud:dungeon_map")
            .modId("odin")
            .modName("Odin")
            .name("Dungeon Map")
            .category("Dungeon Map")
            .modulePath("odin.dungeon.dungeon_map")
            .position(() -> 0, () -> 0, x -> {}, y -> {})
            .build();
        HudWidget scoreHud = HudWidget.builder()
            .id("skyblocker:hud:score_hud")
            .modId("skyblocker")
            .modName("Skyblocker")
            .name("Dungeon Score")
            .category("HUD Widget")
            .position(() -> 0, () -> 0, x -> {}, y -> {})
            .build();
        HudWidget simonHud = HudWidget.builder()
            .id("odin:hud:simon_timer")
            .modId("odin")
            .modName("Odin")
            .name("Simon Says — Timer")
            .category("Simon Says")
            .modulePath("odin.boss.simon_says")
            .position(() -> 0, () -> 0, x -> {}, y -> {})
            .build();

        var res = CustomMenuManager.evaluateFull(
            layout,
            List.of(mapToggle, mapScale, mapInfo, simonToggle),
            List.of(),
            List.of(mapHud, scoreHud, simonHud),
            false
        );

        assertEquals(1, res.sections().size());
        var dungeons = res.sections().getFirst();
        assertEquals(3, dungeons.roots().size());

        // 1. Explicit cohesive module combining two module paths + explicit HUD + explicit toggle
        var mapNode = dungeons.roots().get(0);
        assertTrue(mapNode.isModule());
        assertEquals("Dungeon Map", mapNode.title());
        assertEquals(3, mapNode.totalSettings());
        ConfigModule mapMod = mapNode.module();
        assertEquals("Combined dungeon map settings and overlay", mapMod.description());
        assertEquals(mapToggle, mapMod.primaryToggle());
        assertEquals(List.of(mapHud), mapMod.hudWidgets());

        // 2. HUD-only configurable module still appears with its linked HUD
        var scoreNode = dungeons.roots().get(1);
        assertTrue(scoreNode.isModule());
        assertEquals("Score Overlay Only", scoreNode.title());
        assertEquals(0, scoreNode.totalSettings());
        assertEquals(List.of(scoreHud), scoreNode.module().hudWidgets());

        // 3. Standard ModuleRef automatically synthesizes a cohesive module and links its HUD
        var simonNode = dungeons.roots().get(2);
        assertTrue(simonNode.isModule());
        assertEquals(simonToggle, simonNode.module().primaryToggle());
        assertEquals(List.of(simonHud), simonNode.module().hudWidgets());

        // 4. Bidirectional lookup: HUD -> Module
        assertEquals(mapMod, res.moduleForHud(mapHud));
        assertEquals(scoreNode.module(), res.moduleForHud(scoreHud));
        assertEquals(simonNode.module(), res.moduleForHud(simonHud));
    }

    @Test
    void evaluateFullWithLargeDatasetAndBundledDefaultLayoutStaysFast() {
        CustomMenuLayout layout = CustomMenuManager.defaultLayout();
        assertTrue(layout.hasContent());

        String[] mods = { "skyhanni", "skyblocker", "odin", "sbo", "feesh", "stella", "dungeonsguide" };
        String[] cats = { "Dungeons", "Mining", "Farming", "Fishing", "Slayer", "Garden", "Crimson Isle", "GUI" };
        List<SettingEntry> settings = new java.util.ArrayList<>(4000);
        List<HudWidget> huds = new java.util.ArrayList<>(300);

        for (int i = 0; i < 4000; i++) {
            String mod = mods[i % mods.length];
            String cat = cats[(i / mods.length) % cats.length];
            String sub = "Feature " + ((i / 10) % 40);
            settings.add(setting(mod + ":perf_" + i, mod, mod, cat, sub, i % 10 == 0 ? "Enabled" : ("Option " + (i % 10))));
        }
        for (int i = 0; i < 300; i++) {
            String mod = mods[i % mods.length];
            huds.add(HudWidget.builder()
                .id(mod + ":hud_" + i)
                .modId(mod)
                .modName(mod)
                .name("Feature " + (i % 40) + " — Position")
                .category("HUD")
                .position(() -> 0, () -> 0, x -> {}, y -> {})
                .build());
        }

        // Warm up JIT once, then measure
        CustomMenuManager.evaluateFull(layout, settings, List.of(), huds, true);
        long startNs = System.nanoTime();
        var res = CustomMenuManager.evaluateFull(layout, settings, List.of(), huds, true);
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertFalse(res.sections().isEmpty());
        assertTrue(elapsedMs < 500, "Expected evaluateFull on 4,000 settings + 300 HUDs to finish quickly, took " + elapsedMs + "ms");
    }
}
