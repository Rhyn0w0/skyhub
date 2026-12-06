package dev.skyhub.config;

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
    void parsesLenientJsonWithCommentsAndTrailingCommas() {
        String jsonc = """
            // User custom layout with comments & trailing commas
            {
              "name": "Dungeon Sweats",
              "catchAllSectionId": "other",
              "sections": [
                {
                  "id": "f7",
                  "title": "Floor 7",
                  "color": "#A855F7",
                  "sections": [
                    {
                      "title": "Terminals",
                      "match": {
                        "keywords": ["terminal", "melody"],
                      },
                    },
                  ],
                  "match": {
                    "featureTypes": ["DUNGEONS"],
                    "excludeIds": ["odin:secret:ignored"],
                  },
                },
                {
                  "id": "other",
                  "title": "Everything Else",
                },
              ],
            }
            """;

        CustomMenuLayout layout = CustomMenuManager.parseLenient(jsonc);
        assertNotNull(layout);
        assertEquals("Dungeon Sweats", layout.name);
        assertEquals(2, layout.sections.size());

        List<SettingEntry> all = List.of(
            setting("odin:f7:term", "odin", "Odin", "Floor 7", "", "Terminal Solver"),
            setting("skyblocker:dng:map", "skyblocker", "Skyblocker", "Dungeons", "Map", "Dungeon Map"),
            setting("odin:secret:ignored", "odin", "Odin", "Dungeons", "", "Ignored Secret"),
            setting("skyhanni:garden:pest", "skyhanni", "SkyHanni", "Garden", "", "Pest Finder")
        );

        var evaluated = CustomMenuManager.evaluate(layout, all);
        assertEquals(2, evaluated.size());

        var f7 = evaluated.get(0);
        assertEquals("Floor 7", f7.title());
        assertEquals(2, f7.entries().size()); // term + map (ignored excluded!)

        // Explicit nested "Terminals" child section + auto-grouped remainder
        var rows = SettingTreeBuilder.flatten(f7.roots(), Set.of(), true);
        assertTrue(rows.stream().anyMatch(r -> r instanceof SettingTreeBuilder.SectionHeaderRow h && h.node().title().equals("Terminals")));

        var other = evaluated.get(1);
        assertEquals(2, other.entries().size()); // pest + ignored (landed in catch-all)
    }

    @Test
    void writesDefaultTemplateAndIgnoresMalformedJson(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("broken.json"), "{ not valid json !!!");
        Files.writeString(tempDir.resolve("valid.json"), """
            {
              "name": "Mining Focus",
              "sections": [
                { "id": "mine", "title": "Mining", "match": { "ids": ["skyhanni:mc:mining.*"] } }
              ]
            }
            """);

        CustomMenuManager mgr = CustomMenuManager.getInstance();
        mgr.reloadFrom(tempDir);

        assertTrue(Files.exists(tempDir.resolve(CustomMenuManager.DEFAULT_TEMPLATE_FILE)));
        // Default template + valid.json both loaded; broken.json cleanly skipped
        assertEquals(2, mgr.menus().size());
        assertNotNull(mgr.findByFileName("valid.json"));
        assertNotNull(mgr.findByFileName(CustomMenuManager.DEFAULT_TEMPLATE_FILE));
    }

    @Test
    void defaultByTypeLayoutGroupsIdenticalCrossModFeaturesAdjacent() {
        CustomMenuLayout layout = CustomMenuManager.defaultByTypeLayout();
        assertNotNull(layout);
        assertTrue(layout.sections.size() >= 14);

        List<SettingEntry> all = List.of(
            setting("odin:dng:ss", "odin", "Odin", "Floor 7", "Devices", "Simon Says Solver"),
            setting("skyblocker:dng:ss", "skyblocker", "Skyblocker", "Dungeons", "Floor 7", "Simon Says Solver"),
            setting("skyhanni:dng:arrow", "skyhanni", "SkyHanni", "Dungeons", "Solvers", "Arrow Align Solver"),
            setting("odin:dng:term", "odin", "Odin", "Floor 7", "", "Terminal Solver"),
            setting("skyblocker:dng:term", "skyblocker", "Skyblocker", "Dungeons", "Terminals", "Melody Terminal"),
            setting("skyhanni:slayer:eman", "skyhanni", "SkyHanni", "Slayers", "Enderman", "Voidgloom Beacon Warning"),
            setting("skyblocker:slayer:eman", "skyblocker", "Skyblocker", "Slayers", "Enderman", "Voidgloom Beacon Warning")
        );

        var evaluated = CustomMenuManager.evaluate(layout, all);
        var dungeons = evaluated.stream().filter(s -> s.id().equals("dungeons")).findFirst().orElseThrow();

        var deviceNode = dungeons.roots().stream()
            .filter(n -> n.title().equals("Device Solvers"))
            .findFirst().orElseThrow();
        assertEquals(3, deviceNode.entries().size());
        // Sorted by feature name then mod priority: Arrow Align first, then both Simon Says Solvers adjacent!
        assertEquals("Arrow Align Solver", deviceNode.entries().get(0).name());
        assertEquals("Simon Says Solver", deviceNode.entries().get(1).name());
        assertEquals("Simon Says Solver", deviceNode.entries().get(2).name());

        var termNode = dungeons.roots().stream()
            .filter(n -> n.title().equals("Terminal Solvers"))
            .findFirst().orElseThrow();
        assertEquals(2, termNode.entries().size());

        var slayers = evaluated.stream().filter(s -> s.id().equals("slayers")).findFirst().orElseThrow();
        var emanNode = slayers.roots().stream()
            .filter(n -> n.title().equals("Enderman (Voidgloom)"))
            .findFirst().orElseThrow();
        assertEquals(2, emanNode.entries().size());
    }

    @Test
    void defaultByTypeLayoutPreventsModNameAndSubstringFlooding() {
        CustomMenuLayout layout = CustomMenuManager.defaultByTypeLayout();

        List<SettingEntry> all = List.of(
            // Skyblocker Inventory item must go to Tooltips, NOT Storage ("lock" in "Skyblocker")
            setting("sb:inv:pet", "skyblocker", "Skyblocker", "Inventory", "Tooltips", "Pet Level Display"),
            // Skyblocker Chat mention must go to Mentions, NOT Chat Filters ("block" in "Skyblocker")
            setting("sb:chat:mention", "skyblocker", "Skyblocker", "Chat", "", "Guild Mention Sound"),
            // Blaze Slayer must land in Slayers -> Blaze, NOT Dungeons
            setting("sh:slayer:blaze", "skyhanni", "SkyHanni", "Slayer", "Blaze", "Blaze Pillar Warning"),
            // Farming Trapper must land in Trapper & Barn, NOT Pests ("trap" in "trapper")
            setting("sh:farm:trap", "skyhanni", "SkyHanni", "Farming", "Trapper", "Trevor Location"),
            // Farming Crop Rate must NOT land in Pests ("rat" in "rate")
            setting("sh:farm:rate", "skyhanni", "SkyHanni", "Garden", "Crops", "Crop Rate Display"),
            // Warps must land in General -> Warps & Quick Navigation
            setting("sb:nav:warp", "skyblocker", "Skyblocker", "Quick Navigation", "", "Hub Warp")
        );

        var evaluated = CustomMenuManager.evaluate(layout, all);

        var inv = evaluated.stream().filter(s -> s.id().equals("inventory")).findFirst().orElseThrow();
        assertTrue(inv.roots().stream().anyMatch(n -> n.title().equals("Item Tooltips, Pets & Museum") && n.totalSettings() == 1));
        assertTrue(inv.roots().stream().noneMatch(n -> n.title().equals("Storage, Backpacks & Wardrobe")));

        var chat = evaluated.stream().filter(s -> s.id().equals("chat")).findFirst().orElseThrow();
        assertTrue(chat.roots().stream().anyMatch(n -> n.title().equals("Mentions, Guild & Co-op") && n.totalSettings() == 1));
        assertTrue(chat.roots().stream().noneMatch(n -> n.title().equals("Chat Filters & Compacting")));

        var dungeons = evaluated.stream().filter(s -> s.id().equals("dungeons")).findFirst().orElseThrow();
        assertTrue(dungeons.entries().isEmpty());

        var slayers = evaluated.stream().filter(s -> s.id().equals("slayers")).findFirst().orElseThrow();
        assertTrue(slayers.roots().stream().anyMatch(n -> n.title().equals("Blaze (Inferno Demonlord)") && n.totalSettings() == 1));

        var farming = evaluated.stream().filter(s -> s.id().equals("farming")).findFirst().orElseThrow();
        assertTrue(farming.roots().stream().anyMatch(n -> n.title().equals("Trapper & Barn") && n.totalSettings() == 1));
        assertTrue(farming.roots().stream().anyMatch(n -> n.title().equals("Crops, Fortune & Contests") && n.totalSettings() == 1));
        assertTrue(farming.roots().stream().noneMatch(n -> n.title().equals("Pests & Vacuum")));

        var general = evaluated.stream().filter(s -> s.id().equals("general")).findFirst().orElseThrow();
        assertTrue(general.roots().stream().anyMatch(n -> n.title().equals("Warps & Quick Navigation") && n.totalSettings() == 1));
    }

    @Test
    void routesShorthandsSboRiftAndFormerOtherBucketItemsCorrectly() {
        CustomMenuLayout layout = CustomMenuManager.defaultByTypeLayout();

        List<SettingEntry> all = List.of(
            setting("odin:dng:f7", "odin", "Odin", "Dungeons", "F7", "Storm Crush"),
            setting("sh:dng:pf", "skyhanni", "SkyHanni", "Dungeons", "", "Better Party Finder"),
            setting("sbo:rift:enigma", "sbo", "SBO", "Rift", "", "Enigma Souls"),
            setting("sh:mine:flow", "skyhanni", "SkyHanni", "Mining", "", "Flowstate Tracker"),
            setting("feesh:fish:reset", "feesh", "Feesh", "Fishing", "", "Autoreset [Session] on closing game")
        );

        var evaluated = CustomMenuManager.evaluate(layout, all);

        var dungeons = evaluated.stream().filter(s -> s.id().equals("dungeons")).findFirst().orElseThrow();
        assertTrue(dungeons.roots().stream().anyMatch(n -> n.title().equals("Bosses & Floor 7 / M7") && n.totalSettings() == 1));
        assertTrue(dungeons.roots().stream().anyMatch(n -> n.title().equals("Spirit Leap, Croesus & Party") && n.totalSettings() == 1));

        var combat = evaluated.stream().filter(s -> s.id().equals("combat")).findFirst().orElseThrow();
        assertTrue(combat.roots().stream().anyMatch(n -> n.title().equals("The Rift") && n.totalSettings() == 1));
        assertTrue(combat.roots().stream().noneMatch(n -> n.title().equals("Diana & Mythological")));

        var mining = evaluated.stream().filter(s -> s.id().equals("mining")).findFirst().orElseThrow();
        assertTrue(mining.roots().stream().anyMatch(n -> n.title().equals("Drills, Gemstones & Ping") && n.totalSettings() == 1));

        var fishing = evaluated.stream().filter(s -> s.id().equals("fishing")).findFirst().orElseThrow();
        assertTrue(fishing.roots().stream().anyMatch(n -> n.title().equals("Trackers & Counters") && n.totalSettings() == 1));
    }
}
