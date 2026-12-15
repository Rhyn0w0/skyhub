package dev.skyhub.config;

import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ModuleCommandTest {

    private static SettingEntry setting(String id, String modId, String modName, String cat, String sub, String name) {
        AtomicBoolean state = new AtomicBoolean(true);
        return SettingEntry.builder()
            .id(id)
            .modId(modId)
            .modName(modName)
            .category(cat)
            .subcategory(sub)
            .name(name)
            .type(SettingType.BOOLEAN)
            .access(new SettingAccess() {
                @Override public Object get() { return state.get(); }
                @Override public boolean set(Object v) { state.set(Boolean.TRUE.equals(v)); return true; }
                @Override public Object defaultValue() { return true; }
            })
            .build();
    }

    @Test
    void parsesHyphenatedSectionAndSubsection() {
        var parsed = ModuleCommand.parse("skyrise.dungeons.* Dungeons Easy-Terminals");
        assertEquals(ModuleCommand.Action.PLACE, parsed.action());
        assertEquals("skyrise.dungeons.*", parsed.path());
        assertEquals("Dungeons", parsed.section());
        assertEquals(List.of("Easy Terminals"), parsed.subsections());
        assertEquals("Dungeons / Easy Terminals", parsed.targetDisplay());
    }

    @Test
    void parsesSlashDelimitedAndQuotedAndMultiWordTargets() {
        var slash = ModuleCommand.parse("skyrise.dungeons.* Dungeons/Easy-Terminals/Floor-7");
        assertEquals(ModuleCommand.Action.PLACE, slash.action());
        assertEquals("Dungeons", slash.section());
        assertEquals(List.of("Easy Terminals", "Floor 7"), slash.subsections());

        var quoted = ModuleCommand.parse("skyrise.combat \"Combat & Diana\" \"My-Solvers\"");
        assertEquals(ModuleCommand.Action.PLACE, quoted.action());
        assertEquals("Combat & Diana", quoted.section());
        assertEquals(List.of("My-Solvers"), quoted.subsections());

        var multiWord = ModuleCommand.parse("skyrise.dungeons.* Dungeons Easy Terminals");
        assertEquals(ModuleCommand.Action.PLACE, multiWord.action());
        assertEquals("Dungeons", multiWord.section());
        assertEquals(List.of("Easy Terminals"), multiWord.subsections());

        var sectionOnly = ModuleCommand.parse("skyrise.mining Mining");
        assertEquals(ModuleCommand.Action.PLACE, sectionOnly.action());
        assertEquals("Mining", sectionOnly.section());
        assertTrue(sectionOnly.subsections().isEmpty());
    }

    @Test
    void parsesSubcommandsAndExtractsModId() {
        assertEquals(ModuleCommand.Action.LIST, ModuleCommand.parse("").action());
        assertEquals(ModuleCommand.Action.LIST, ModuleCommand.parse("list").action());
        assertEquals(ModuleCommand.Action.RESET, ModuleCommand.parse("reset").action());
        assertEquals(ModuleCommand.Action.RESET, ModuleCommand.parse("clear").action());

        var hide = ModuleCommand.parse("hide skyrise.dungeons.*");
        assertEquals(ModuleCommand.Action.HIDE, hide.action());
        assertEquals("skyrise.dungeons.*", hide.path());

        var remove = ModuleCommand.parse("remove skyrise.dungeons.*");
        assertEquals(ModuleCommand.Action.REMOVE, remove.action());
        assertEquals("skyrise.dungeons.*", remove.path());

        assertEquals("skyrise", ModuleCommand.extractModId("skyrise.dungeons.*"));
        assertNull(ModuleCommand.extractModId("*.dungeons"));
    }

    @Test
    void appliesModuleOverridesToDefaultLayoutAndMovesExistingModules() {
        SkyHubConfig cfg = SkyHubConfig.fromJson("{}");
        cfg.setModuleOverride("skyrise.dungeons.*", "Dungeons", List.of("Easy Terminals"));
        cfg.setModuleOverride("odin.boss.simon_says", "Dungeons", List.of("Easy Terminals"));
        cfg.setModuleOverride("skyrise.mining", "Skyrise Custom", List.of());
        cfg.hideModuleOverride("skyrise.hidden");

        // Round-trip through JSON
        SkyHubConfig reloaded = SkyHubConfig.fromJson(cfg.toJson());
        assertEquals(4, reloaded.moduleOverrides().size());

        CustomMenuLayout overridden = CustomMenuManager.applyOverrides(
            CustomMenuManager.defaultLayout(),
            reloaded.moduleOverrides()
        );

        List<SettingEntry> settings = List.of(
            setting("sr:d:t1", "skyrise", "Skyrise", "Dungeons", "Terminals", "Auto Click"),
            setting("sr:d:t2", "skyrise", "Skyrise", "Dungeons", "Terminals", "Fast Delay"),
            setting("odin:ss", "odin", "Odin", "Boss", "Simon Says", "Enable Simon Says"),
            setting("sr:m:1", "skyrise", "Skyrise", "Mining", "", "Mithril Helper"),
            setting("sr:h:1", "skyrise", "Skyrise", "Hidden", "", "Secret Debug")
        );

        var res = CustomMenuManager.evaluateFull(overridden, settings, List.of());

        // Dungeons -> Easy Terminals has both skyrise.dungeons.* (unwrapped inline) and moved odin.boss.simon_says
        var dungeons = res.sections().stream().filter(s -> s.id().equals("dungeons")).findFirst().orElseThrow();
        var easyTerms = dungeons.roots().stream()
            .filter(r -> r.title().equals("Easy Terminals"))
            .findFirst()
            .orElseThrow();
        assertEquals(3, easyTerms.totalSettings());
        assertEquals(2, easyTerms.entries().size(), "skyrise.dungeons.* should unwrap inline inside Easy Terminals");

        // odin.boss.simon_says should no longer be in Device Solvers
        assertTrue(dungeons.roots().stream().noneMatch(r -> r.title().equals("Device Solvers")));

        // New custom top-level section created before Mod Settings / Dev
        var customSec = res.sections().stream()
            .filter(s -> s.title().equals("Skyrise Custom"))
            .findFirst()
            .orElseThrow();
        assertEquals(1, customSec.entries().size());

        // Hidden module excluded
        assertTrue(res.hiddenSettingIds().contains("sr:h:1"));
    }
}
