package dev.skyhub.ui;

import dev.skyhub.model.SettingAccess;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.model.SettingType;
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
    void groupNavigationKeepsCustomOrderAndIndependentChildExpansion() {
        var group = new SettingTreeBuilder.SectionNode("dungeons", "Dungeons", 0, 0, null);
        var child = new SettingTreeBuilder.SectionNode("maps", "Maps", 1, 0, null);
        var before = setting("odin", "Odin", "Dungeons", "", "Timer");
        var inside = setting("odin", "Odin", "Dungeons", "Maps", "Scale");
        var after = setting("odin", "Odin", "Dungeons", "", "Score");
        child.addOrderedEntry(inside);
        group.addOrderedEntry(before);
        group.addOrderedChild(child);
        group.addOrderedEntry(after);

        var rows = SettingTreeBuilder.flattenContents(group, Set.of("maps"));
        assertEquals(4, rows.size());
        assertEquals(before, assertInstanceOf(SettingTreeBuilder.SettingItemRow.class, rows.getFirst()).entry());
        assertEquals(child, assertInstanceOf(SettingTreeBuilder.SectionHeaderRow.class, rows.get(1)).node());
        assertEquals(inside, assertInstanceOf(SettingTreeBuilder.SettingItemRow.class, rows.get(2)).entry());
        assertEquals(after, assertInstanceOf(SettingTreeBuilder.SettingItemRow.class, rows.getLast()).entry());
        assertEquals(3, SettingTreeBuilder.flattenContents(group, Set.of()).size());
        assertEquals(1, SettingTreeBuilder.flatten(List.of(group), Set.of(), false).size());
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
}
