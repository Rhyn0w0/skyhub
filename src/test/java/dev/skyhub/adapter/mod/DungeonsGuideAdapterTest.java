package dev.skyhub.adapter.mod;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DungeonsGuideAdapterTest {
    @Test
    void splitsDottedCategoriesAndBuildsSubcategories() {
        assertArrayEquals(new String[]{"Dungeon HUD", "In Dungeon HUD"},
            DungeonsGuideAdapter.splitCategory("Dungeon HUD.In Dungeon HUD"));
        assertArrayEquals(new String[]{"Secrets", "Pathfinding / Routes"},
            DungeonsGuideAdapter.splitCategory("Secrets.Pathfinding.Routes"));
        assertArrayEquals(new String[]{"Solvers", ""},
            DungeonsGuideAdapter.splitCategory("Solvers"));
        assertArrayEquals(new String[]{"General", ""},
            DungeonsGuideAdapter.splitCategory(""));
        assertArrayEquals(new String[]{"General", ""},
            DungeonsGuideAdapter.splitCategory(null));

        assertEquals("In Dungeon HUD / Display Current Score",
            DungeonsGuideAdapter.buildParamSubcategory("In Dungeon HUD", "Display Current Score"));
        assertEquals("Display Current Score",
            DungeonsGuideAdapter.buildParamSubcategory("", "Display Current Score"));
        assertEquals("Solvers",
            DungeonsGuideAdapter.buildParamSubcategory("Solvers", "Solvers"));
    }

    @Test
    void exposesStableMetadata() {
        var adapter = new DungeonsGuideAdapter();
        assertEquals("Dungeons Guide", adapter.name());
        assertTrue(adapter.priority() >= 10 && adapter.priority() <= 49);
    }
}
