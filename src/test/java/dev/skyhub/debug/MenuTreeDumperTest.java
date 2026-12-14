package dev.skyhub.debug;

import dev.skyhub.config.CustomMenuManager;
import dev.skyhub.model.ModEntry;
import dev.skyhub.model.SettingAccess;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.model.SettingType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MenuTreeDumperTest {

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
    void dumpsTextAndJsonMenuTreesWithDiagnostics(@TempDir Path tempDir) throws Exception {
        List<ModEntry> mods = List.of(
            new ModEntry("skyhanni", "SkyHanni", "9.6.0"),
            new ModEntry("odin", "Odin", "0.3.6")
        );
        List<SettingEntry> settings = List.of(
            setting("sh:dng:trinity", "skyhanni", "SkyHanni", "Dungeon", "Trinity Helper", "Enabled"),
            setting("odin:boss:ss", "odin", "Odin", "Boss", "Simon Says", "Block Wrong Clicks"),
            setting("odin:boss:aa", "odin", "Odin", "Boss", "Arrow Align", "Block Wrong Clicks"),
            setting("sh:slayer:blaze", "skyhanni", "SkyHanni", "Slayer", "Blaze", "Blaze Pillar Warning")
        );

        MenuTreeDumper.DumpResult res = MenuTreeDumper.dumpTo(
            tempDir,
            "Default",
            CustomMenuManager.defaultLayout(),
            mods,
            settings,
            12
        );

        assertTrue(Files.isRegularFile(res.textFile()));
        assertTrue(Files.isRegularFile(res.jsonFile()));
        assertTrue(Files.isRegularFile(tempDir.resolve(MenuTreeDumper.STARTER_MENU_FILE)));
        assertEquals(2, res.totalMods());
        assertEquals(4, res.totalSettings());
        assertEquals(12, res.totalHuds());
        assertEquals(0, res.duplicateTitleGroups());
        assertEquals(0, res.bareAmbiguousTitles());

        String text = Files.readString(res.textFile());
        assertTrue(text.contains("Trinity Helper"));
        assertTrue(text.contains("Simon Says"));
        assertTrue(text.contains("Arrow Align"));
        assertTrue(text.contains("## Per-Mod Native Sidebar Categories"));

        String json = Files.readString(res.jsonFile());
        assertTrue(json.contains("\"byType\""));
        assertTrue(json.contains("\"byMod\""));
        assertTrue(json.contains("\"skyhanni.dungeon.trinity_helper\""));
    }

    @Test
    void dumpsWarningNoticesIntoJsonAndText(@TempDir Path tempDir) throws Exception {
        var layout = CustomMenuManager.parseLenient("""
            {
              "Dungeons": [ "skyhanni.dungeons.nonexistent" ]
            }
            """);
        ModEntry sh = new ModEntry("skyhanni", "SkyHanni", "9.6.0");
        sh.addAdapterError("SkyHanni failed (Boom)");
        sh.setAdapterStatus("SkyHanni (fallback)", dev.skyhub.model.AdapterHealth.FALLBACK_ONLY, "Disabled");

        MenuTreeDumper.DumpResult res = MenuTreeDumper.dumpTo(
            tempDir,
            "Pack Menu",
            layout,
            List.of(sh),
            List.of(setting("sh:dng:map", "skyhanni", "SkyHanni", "Dungeons", "Map", "Enabled")),
            0
        );

        String json = Files.readString(res.jsonFile());
        assertTrue(json.contains("\"notices\""));
        assertTrue(json.contains("SkyHanni failed (Boom)"));
        assertTrue(json.contains("skyhanni.dungeons.nonexistent"));
    }

    @Test
    void dumpsAllSettingsIncludingHiddenModules(@TempDir Path tempDir) throws Exception {
        var layout = CustomMenuManager.parseLenient("""
            {
              "Dungeons": [ "skyhanni.dungeon.map" ],
              "Hidden": [ "skyocean.party_finder" ]
            }
            """);

        MenuTreeDumper.DumpResult res = MenuTreeDumper.dumpTo(
            tempDir,
            "Custom Pack",
            layout,
            List.of(new ModEntry("skyhanni", "SkyHanni", "9.6"), new ModEntry("skyocean", "SkyOcean", "1.0")),
            List.of(
                setting("sh:dng:map", "skyhanni", "SkyHanni", "Dungeon", "Map", "Enabled"),
                setting("so:pf:en", "skyocean", "SkyOcean", "Party Finder", "", "Enabled")
            ),
            0
        );

        String json = Files.readString(res.jsonFile());
        assertTrue(json.contains("\"allSettings\""));
        assertTrue(json.contains("\"so:pf:en\""));
        assertTrue(json.contains("\"skyocean.party_finder.enabled\""));
    }
}
