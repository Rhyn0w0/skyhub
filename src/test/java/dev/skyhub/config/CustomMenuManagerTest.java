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
}
