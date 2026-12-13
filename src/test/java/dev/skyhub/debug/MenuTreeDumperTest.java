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
            "Default By Feature",
            CustomMenuManager.defaultByTypeLayout(),
            mods,
            settings,
            12
        );

        assertTrue(Files.isRegularFile(res.textFile()));
        assertTrue(Files.isRegularFile(res.jsonFile()));
        assertEquals(2, res.totalMods());
        assertEquals(4, res.totalSettings());
        assertEquals(12, res.totalHuds());
        assertEquals(0, res.duplicateTitleGroups());
        assertEquals(0, res.bareAmbiguousTitles());

        String text = Files.readString(res.textFile());
        assertTrue(text.contains("Trinity Helper \u2014 Enabled"));
        assertTrue(text.contains("Simon Says \u2014 Block Wrong Clicks"));
        assertTrue(text.contains("Arrow Align \u2014 Block Wrong Clicks"));
        assertTrue(text.contains("## Per-Mod Native Sidebar Categories"));

        String json = Files.readString(res.jsonFile());
        assertTrue(json.contains("\"byType\""));
        assertTrue(json.contains("\"byMod\""));
        assertTrue(json.contains("\"Trinity Helper \u2014 Enabled\""));
    }
}
