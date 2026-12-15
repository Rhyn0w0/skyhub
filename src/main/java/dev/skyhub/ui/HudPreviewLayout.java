package dev.skyhub.ui;

import java.util.ArrayList;
import java.util.List;

/** Chooses readable previews without moving any of the underlying HUDs. */
final class HudPreviewLayout {
    record Bounds(int x, int y, int width, int height) {
        boolean overlaps(Bounds other) {
            return x < other.x + other.width + 2 && other.x < x + width + 2
                && y < other.y + other.height + 2 && other.y < y + height + 2;
        }
    }

    private final List<Bounds> occupied = new ArrayList<>();

    boolean reserve(Bounds bounds) {
        for (Bounds existing : occupied) {
            if (existing.overlaps(bounds)) return false;
        }
        occupied.add(bounds);
        return true;
    }
}
