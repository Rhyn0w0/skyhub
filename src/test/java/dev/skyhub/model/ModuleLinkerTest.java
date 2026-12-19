package dev.skyhub.model;

import dev.uniconfig.api.ConfigModule;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ModuleLinkerTest {

    private static SettingEntry boolSetting(
        String id,
        String modId,
        String modName,
        String category,
        String subcategory,
        String name,
        String desc,
        List<String> tags,
        AtomicBoolean state
    ) {
        return SettingEntry.builder()
            .id(id)
            .modId(modId)
            .modName(modName)
            .category(category)
            .subcategory(subcategory)
            .name(name)
            .description(desc)
            .searchTags(tags)
            .type(SettingType.BOOLEAN)
            .access(new SettingAccess() {
                @Override public Object get() { return state.get(); }
                @Override public boolean set(Object v) { state.set(Boolean.TRUE.equals(v)); return true; }
            })
            .build();
    }

    private static HudWidget hud(String id, String modId, String modName, String name, String category, String modulePath) {
        return HudWidget.builder()
            .id(id)
            .modId(modId)
            .modName(modName)
            .name(name)
            .category(category)
            .modulePath(modulePath)
            .position(() -> 10, () -> 10, x -> {}, y -> {})
            .build();
    }

    @Test
    void linksByExactModulePathAndInfersPrimaryToggle() {
        AtomicBoolean enabled = new AtomicBoolean(true);
        SettingEntry toggle = boolSetting(
            "odin:mod:Simon Says", "odin", "Odin", "Boss", "Simon Says",
            "Simon Says (Module)", "Solves Simon Says device", List.of("odin"), enabled
        );
        SettingEntry wrongClicks = boolSetting(
            "odin:set:Simon Says:Block Wrong Clicks", "odin", "Odin", "Boss", "Simon Says",
            "Block Wrong Clicks", "", List.of("odin"), new AtomicBoolean(false)
        );
        HudWidget simonHud = hud("odin:hud:0:Simon Says — Timer", "odin", "Odin", "Simon Says — Timer", "Simon Says", "odin.boss.simon_says");
        HudWidget otherHud = hud("odin:hud:1:Arrow Align", "odin", "Odin", "Arrow Align", "Arrow Align", "odin.boss.arrow_align");

        List<ConfigModule> modules = ModuleLinker.synthesizeModules(
            List.of(toggle, wrongClicks),
            List.of(simonHud, otherHud)
        );

        assertEquals(1, modules.size());
        ConfigModule mod = modules.getFirst();
        assertEquals("Simon Says", mod.title());
        assertEquals("Solves Simon Says device", mod.description());
        assertTrue(mod.hasPrimaryToggle());
        assertEquals(toggle, mod.primaryToggle());
        assertTrue(mod.isEnabled());
        assertTrue(mod.toggleEnabled());
        assertFalse(mod.isEnabled());
        assertEquals(List.of(simonHud), mod.hudWidgets());

        Map<String, ConfigModule> byHud = ModuleLinker.indexByHudId(modules);
        assertEquals(mod, byHud.get(simonHud.id()));
        assertNull(byHud.get(otherHud.id()));
    }

    @Test
    void linksBySearchTagPathAndSameModHeuristicsWithoutCrossModBleed() {
        SettingEntry shSetting = boolSetting(
            "sh:livid:enabled", "skyhanni", "SkyHanni", "Dungeon", "Livid Solver",
            "Enabled", "", List.of("moulconfig", "dungeon.lividFinder.enabled"), new AtomicBoolean(true)
        );
        SettingEntry stellaSetting = boolSetting(
            "stella:room:enabled", "stella", "Stella", "Dungeons", "Room Name",
            "Enable Room Name", "", List.of("stella"), new AtomicBoolean(true)
        );

        HudWidget shHud = hud("skyhanni:pos:dungeon.lividFinder.pos", "skyhanni", "SkyHanni", "Livid Position", "Dungeon", "skyhanni.dungeon.livid_finder");
        HudWidget stellaHud = hud("stella:hud:roomName", "stella", "Stella", "Room Name HUD", "HUD", "");
        HudWidget wrongModHud = hud("skyblocker:hud:roomName", "skyblocker", "Skyblocker", "Room Name HUD", "HUD", "");

        List<ConfigModule> modules = ModuleLinker.synthesizeModules(
            List.of(shSetting, stellaSetting),
            List.of(shHud, stellaHud, wrongModHud)
        );

        assertEquals(2, modules.size());
        assertEquals(List.of(shHud), modules.get(0).hudWidgets());
        assertEquals(List.of(stellaHud), modules.get(1).hudWidgets());
    }

    @Test
    void explicitHudPatternsAndToggleOverrideAutoLinking() {
        SettingEntry a = boolSetting("odin:a", "odin", "Odin", "Dungeon", "Map", "Enabled", "", List.of(), new AtomicBoolean(true));
        SettingEntry b = boolSetting("odin:b", "odin", "Odin", "Dungeon", "Map", "Boss Map", "", List.of(), new AtomicBoolean(false));
        HudWidget h1 = hud("odin:hud:map", "odin", "Odin", "Dungeon Map", "Map", "odin.dungeon.map");
        HudWidget h2 = hud("stella:hud:map", "stella", "Stella", "StellaNav Map", "HUD", "");

        ConfigModule mod = ModuleLinker.buildModule(
            "custom_map",
            "Custom Map",
            "My custom map module",
            "odin.dungeon.map",
            List.of(a, b),
            List.of(h1, h2),
            List.of("stella:hud:*"),
            "odin:b"
        );

        assertEquals(b, mod.primaryToggle());
        assertEquals("My custom map module", mod.description());
        assertEquals(List.of(h2), mod.hudWidgets());
    }
}
