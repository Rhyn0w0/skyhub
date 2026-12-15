package dev.skyhub.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HudViewportTest {
    @Test
    void entireDisplayIsReachableWithBothPanelsOpen() {
        checkViewport(720, 450, 180);
        checkViewport(320, 240, 108);
        checkViewport(960, 540, 0);
    }

    private void checkViewport(int width, int height, int sidebar) {
        var view = HudViewport.fit(width, height, sidebar, 30, 38);
        assertTrue(view.left() >= sidebar + 7);
        assertTrue(view.top() >= 37);
        assertTrue(view.left() + width * view.scale() <= width - 7);
        assertTrue(view.top() + height * view.scale() <= height - 45);
        assertEquals(0, view.x(view.left()));
        assertEquals(0, view.y(view.top()));
        assertEquals(width, view.x(view.left() + width * view.scale()), 0.001);
        assertEquals(height, view.y(view.top() + height * view.scale()), 0.001);
    }

    @Test
    void hidingListKeepsCursorMappedToSameHudPosition() {
        for (int sidebar : new int[] {180, 0}) {
            var view = HudViewport.fit(720, 450, sidebar, 30, 38);
            assertEquals(411, Math.round(view.x(view.left() + 411 * view.scale())));
            assertEquals(327, Math.round(view.y(view.top() + 327 * view.scale())));
        }
    }
}
