package dev.skyhub.ui;

import dev.uniconfig.api.ConfigModule;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SettingTreeBuilderTest {

    private static SettingEntry setting(String modId, String modName, String cat, String sub, String name) {
        return SettingEntry.builder()
            .id(modId + ":" + cat + ":" + sub + ":" + name)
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
    void locatingAResultOpensItsAncestorsAndShowsSiblingControls() {
        var target = setting("odin", "Odin", "Dungeon", "Puzzles > Terminal", "Color");
        var sibling = setting("odin", "Odin", "Dungeon", "Puzzles > Terminal", "Scale");
        var other = setting("odin", "Odin", "Dungeon", "Puzzles > Water", "Color");
        var roots = SettingTreeBuilder.buildTree(List.of(target, sibling, other), false, "Dungeon");
        var expanded = new HashSet<String>();
        assertTrue(SettingTreeBuilder.expandPath(roots, target, expanded));
        var controls = SettingTreeBuilder.flatten(roots, expanded, false).stream()
            .filter(SettingTreeBuilder.SettingItemRow.class::isInstance)
            .map(row -> ((SettingTreeBuilder.SettingItemRow) row).entry()).toList();
        assertEquals(List.of(target, sibling), controls);
    }

    @Test
    void buildsRecursiveCollapsibleSectionsAndFlattensCorrectly() {
        List<SettingEntry> entries = List.of(
            setting("skyhanni", "SkyHanni", "Ashfang", "Gravity Orbs", "Enabled"),
            setting("skyhanni", "SkyHanni", "Ashfang", "Gravity Orbs", "Color"),
            setting("skyhanni", "SkyHanni", "Ashfang", "Blazing Souls", "Enabled"),
            setting("skyhanni", "SkyHanni", "Ashfang", "", "Freeze Cooldown")
        );

        var roots = SettingTreeBuilder.buildTree(entries, true, "Crimson Isle");
        assertEquals(1, roots.size());
        assertEquals("SkyHanni", roots.getFirst().title());
        assertEquals(4, roots.getFirst().totalSettings());

        // Collapsed by default -> only 1 header row visible
        var collapsed = SettingTreeBuilder.flatten(roots, Set.of(), false);
        assertEquals(1, collapsed.size());

        // Expand SkyHanni -> Ashfang child section appears
        Set<String> expanded = new HashSet<>();
        expanded.add(roots.getFirst().key());
        var level1 = SettingTreeBuilder.flatten(roots, expanded, false);
        assertEquals(2, level1.size());

        // Force expand all (search mode) -> all headers + all 4 settings visible
        var allExpanded = SettingTreeBuilder.flatten(roots, Set.of(), true);
        long settingCount = allExpanded.stream().filter(r -> r instanceof SettingTreeBuilder.SettingItemRow).count();
        long headerCount = allExpanded.stream().filter(r -> r instanceof SettingTreeBuilder.SectionHeaderRow).count();
        assertEquals(4, settingCount);
        assertEquals(4, headerCount); // SkyHanni, Ashfang, Gravity Orbs, Blazing Souls
    }

    @Test
    void stripsRedundantSelectedCategoryPrefix() {
        List<SettingEntry> entries = List.of(
            setting("skyblocker", "Skyblocker", "Dungeons", "Solvers / Terminals", "Highlight")
        );

        var roots = SettingTreeBuilder.buildTree(entries, true, "Dungeons");
        var expanded = SettingTreeBuilder.flatten(roots, Set.of(), true);
        // Should be Skyblocker -> Solvers -> Terminals -> Highlight (skipping redundant "Dungeons")
        List<String> headerTitles = expanded.stream()
            .filter(r -> r instanceof SettingTreeBuilder.SectionHeaderRow)
            .map(r -> ((SettingTreeBuilder.SectionHeaderRow) r).node().title())
            .toList();
        assertEquals(List.of("Skyblocker", "Solvers", "Terminals"), headerTitles);
    }

    @Test
    void preservesNativeOrderAndSkipsSelectedScopedCategory() {
        List<SettingEntry> entries = List.of(
            setting("skyblocker", "Skyblocker", "Dungeons", "Solvers", "Blaze"),
            setting("skyblocker", "Skyblocker", "Dungeons", "Bazaar/AH", "Profit"),
            setting("skyblocker", "Skyblocker", "Dungeons", "Map", "Dungeon Map")
        );

        // When scoped to "Dungeons", skip redundant "Dungeons" root and keep native order (Solvers, Bazaar/AH, Map)
        var roots = SettingTreeBuilder.buildTree(entries, false, "Dungeons");
        List<String> titles = roots.stream().map(SettingTreeBuilder.SectionNode::title).toList();
        assertEquals(List.of("Solvers", "Bazaar/AH", "Map"), titles);
    }

    @Test
    void preservesAmpersandSubsectionsInSingleModScopedView() {
        List<SettingEntry> entries = List.of(
            setting("mod", "Mod", "Chat & Party", "Chat", "Compact Chat"),
            setting("mod", "Mod", "Chat & Party", "Party", "Auto Warp")
        );

        var roots = SettingTreeBuilder.buildTree(entries, false, "Chat & Party");
        List<String> titles = roots.stream().map(SettingTreeBuilder.SectionNode::title).toList();
        assertEquals(List.of("Chat", "Party"), titles);
    }

    @Test
    void qualifiesAmbiguousAndDuplicateNamesInFlatCrossModSectionsOnly() {
        // Flat By-Type section (e.g. "Other" or "Device Solvers") mixing entries from different subcategories
        SettingTreeBuilder.SectionNode flat = new SettingTreeBuilder.SectionNode("c_other", "Other", 0, 0xFFA855F7, null);
        flat.entries().add(setting("skyhanni", "SkyHanni", "Dungeon", "Trinity Helper", "Enabled"));
        flat.entries().add(setting("skyhanni", "SkyHanni", "Dungeon", "Clicked Blocks", "Lever Color"));
        flat.entries().add(setting("odin", "Odin", "Boss", "Simon Says", "Block Wrong Clicks"));
        flat.entries().add(setting("odin", "Odin", "Boss", "Arrow Align", "Block Wrong Clicks"));
        flat.entries().add(setting("odin", "Odin", "Boss", "Arrow Align", "Arrow Align (Module)"));
        flat.entries().add(setting("skyblocker", "Skyblocker", "Dungeons", "Floor 7", "Enable Quiver Warning"));
        flat.setTotalSettings(flat.entries().size());

        var rows = SettingTreeBuilder.flatten(List.of(flat), Set.of(), true);
        List<String> displayTitles = rows.stream()
            .filter(r -> r instanceof SettingTreeBuilder.SettingItemRow)
            .map(r -> ((SettingTreeBuilder.SettingItemRow) r).displayTitle())
            .toList();

        assertEquals(List.of(
            "Trinity Helper \u2014 Enabled",
            "Clicked Blocks \u2014 Lever Color",
            "Simon Says \u2014 Block Wrong Clicks",
            "Arrow Align \u2014 Block Wrong Clicks",
            "Arrow Align (Module)",
            "Enable Quiver Warning"
        ), displayTitles);

        // When already nested under its own parent section header ("Trinity Helper"), keep concise "Enabled"
        SettingTreeBuilder.SectionNode nested = new SettingTreeBuilder.SectionNode("trinity", "Trinity Helper", 0, 0xFFA855F7, null);
        nested.entries().add(setting("skyhanni", "SkyHanni", "Dungeon", "Trinity Helper", "Enabled"));
        nested.setTotalSettings(1);

        var nestedRows = SettingTreeBuilder.flatten(List.of(nested), Set.of(), true);
        String nestedTitle = nestedRows.stream()
            .filter(r -> r instanceof SettingTreeBuilder.SettingItemRow)
            .map(r -> ((SettingTreeBuilder.SettingItemRow) r).displayTitle())
            .findFirst().orElseThrow();
        assertEquals("Enabled", nestedTitle);
    }

    @Test
    void buildTreeAttachesSynthesizedModulesWithLinkedHudsAndExpandsToModule() {
        SettingEntry enabled = setting("odin", "Odin", "Boss", "Simon Says", "Enabled");
        SettingEntry color = setting("odin", "Odin", "Boss", "Simon Says", "Color");
        HudWidget hud = HudWidget.builder()
            .id("odin:hud:simon_says")
            .modId("odin")
            .modName("Odin")
            .name("Simon Says — Timer")
            .category("Simon Says")
            .modulePath("odin.boss.simon_says")
            .position(() -> 0, () -> 0, x -> {}, y -> {})
            .build();

        var roots = SettingTreeBuilder.buildTree(List.of(enabled, color), List.of(hud), false, null);
        assertEquals(1, roots.size());
        var boss = roots.getFirst();
        var simonNode = boss.children().values().iterator().next();
        assertTrue(simonNode.isModule());
        ConfigModule mod = simonNode.module();
        assertEquals(enabled, mod.primaryToggle());
        assertEquals(List.of(hud), mod.hudWidgets());

        var expanded = new HashSet<String>();
        var found = SettingTreeBuilder.expandPathToModule(roots, mod, expanded);
        assertSame(simonNode, found);
        assertTrue(expanded.contains(boss.key()));
        assertTrue(expanded.contains(simonNode.key()));
    }

    @Test
    void promotingModuleToggleOmitsDuplicateToggleRowAndKeepsSingleToggleModulesCompact() {
        SettingEntry simonEnabled = setting("odin", "Odin", "Boss", "Simon Says", "Enabled");
        SettingEntry simonColor = setting("odin", "Odin", "Boss", "Simon Says", "Color");
        SettingEntry quickOnly = setting("odin", "Odin", "Boss", "Auto Ready", "Enabled");

        var roots = SettingTreeBuilder.buildTree(List.of(simonEnabled, simonColor, quickOnly), List.of(), false, "Boss");
        assertEquals(2, roots.size());

        var rows = SettingTreeBuilder.flatten(roots, Set.of(), true, true);
        // Simon Says card (expanded -> only Color child) + Auto Ready card (single toggle -> not expandable)
        assertEquals(3, rows.size());

        var simonRow = assertInstanceOf(SettingTreeBuilder.SectionHeaderRow.class, rows.get(0));
        assertTrue(simonRow.isModule());
        assertTrue(simonRow.hasExpandableSettings());
        assertTrue(simonRow.expanded());
        assertEquals(40, simonRow.height());

        var colorRow = assertInstanceOf(SettingTreeBuilder.SettingItemRow.class, rows.get(1));
        assertEquals(simonColor, colorRow.entry());

        var autoReadyRow = assertInstanceOf(SettingTreeBuilder.SectionHeaderRow.class, rows.get(2));
        assertTrue(autoReadyRow.isModule());
        assertFalse(autoReadyRow.hasExpandableSettings());
        assertFalse(autoReadyRow.expanded());
    }
}
