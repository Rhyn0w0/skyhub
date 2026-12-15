package dev.skyhub.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HudPreviewLayoutTest {
    @Test
    void selectedPreviewKeepsItsSpaceWhenOtherWidgetsOverlap() {
        var layout = new HudPreviewLayout();
        var selected = new HudPreviewLayout.Bounds(12, 40, 80, 20);
        assertTrue(layout.reserve(selected));
        assertFalse(layout.reserve(selected));
        assertFalse(layout.reserve(new HudPreviewLayout.Bounds(0, 32, 320, 208)));
        assertFalse(layout.reserve(new HudPreviewLayout.Bounds(90, 59, 50, 20)));
        assertTrue(layout.reserve(new HudPreviewLayout.Bounds(94, 40, 50, 20)));
        assertTrue(layout.reserve(new HudPreviewLayout.Bounds(12, 62, 80, 20)));
    }
}
