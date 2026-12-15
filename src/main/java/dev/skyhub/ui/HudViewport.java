package dev.skyhub.ui;

/** Fits the entire game display into the workspace without changing stored HUD coordinates. */
record HudViewport(int left, int top, float scale) {
    static HudViewport fit(int width, int height, int sidebar, int header, int footer) {
        int availableWidth = width - sidebar;
        int availableHeight = height - header - footer;
        float scale = Math.min((availableWidth - 16f) / width, (availableHeight - 16f) / height);
        return new HudViewport(sidebar + Math.round((availableWidth - width * scale) / 2),
            header + Math.round((availableHeight - height * scale) / 2), scale);
    }

    double x(double mouseX) { return (mouseX - left) / scale; }
    double y(double mouseY) { return (mouseY - top) / scale; }
}
