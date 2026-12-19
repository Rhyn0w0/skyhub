package dev.skyhub.ui;

import dev.skyhub.SkyHubClient;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Shared dark obsidian/slate visual design system for SkyHub UI screens.
 */
public final class SkyHubTheme {
    // Surfaces
    public static final int BACKDROP       = 0xBC060A16;
    public static final int PANEL_BG       = 0xFF10192B;
    public static final int SIDEBAR_BG     = 0xFF0B1323;
    public static final int CARD_BG        = 0xFF16233A;
    public static final int CARD_HOVER     = 0xFF203352;
    public static final int CARD_SELECTED  = 0xFF263F60;
    public static final int INPUT_BG       = 0xFF070F20;

    // Borders
    public static final int BORDER_SUBTLE  = 0xFF354C6B;
    public static final int BORDER_ACTIVE  = 0xFF80DEFF;
    public static final int BORDER_MUTED   = 0xFF253954;

    // Text
    public static final int TEXT_PRIMARY   = 0xFFF3F6FF;
    public static final int TEXT_SECONDARY = 0xFFC0D1E8;
    public static final int TEXT_MUTED     = 0xFF93AAC9;

    // Semantic accents
    public static final int ACCENT_CYAN    = 0xFF80DEFF;
    public static final int ACCENT_GREEN   = 0xFF87EDAD;
    public static final int ACCENT_GREEN_BG = 0xFF164333;
    public static final int ACCENT_AMBER   = 0xFFFFD47A;
    public static final int ACCENT_AMBER_BG = 0xFF451A03;
    public static final int ACCENT_RED     = 0xFFEF4444;
    public static final int GUIDE_CENTER   = 0xDDF472B6;
    public static final int GUIDE_EDGE     = 0xDD38BDF8;

    private static final Identifier ICON = Identifier.fromNamespaceAndPath(SkyHubClient.MOD_ID, "icon.png");

    private SkyHubTheme() {}

    public static void drawIcon(GuiGraphicsExtractor g, int x, int y, int size) {
        g.blit(RenderPipelines.GUI_TEXTURED, ICON, x, y, 0, 0, size, size, size, size);
    }

    public static void drawFrame(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        g.fill(x + 2, y + 3, x + w + 2, y + h + 3, 0x80030812);
        drawBox(g, x, y, w, h, PANEL_BG, BORDER_SUBTLE);
        g.horizontalLine(x + 1, x + w - 2, y, 0xFF536F97);
    }

    public static void drawScrollThumb(GuiGraphicsExtractor g, int x, int y, int height, int content, double offset) {
        if (content <= height) return;
        int thumb = Math.max(12, height * height / content);
        int top = y + (int) ((height - thumb) * offset / (content - height));
        g.fill(x, top, x + 2, top + thumb, TEXT_MUTED);
    }

    public static int withAlpha(int argb, int alpha) {
        return ((alpha & 0xFF) << 24) | (argb & 0x00FFFFFF);
    }

    public static void drawBox(GuiGraphicsExtractor g, int x, int y, int w, int h, int fillColor, int borderColor) {
        g.fill(x, y, x + w, y + h, fillColor);
        g.outline(x, y, w, h, borderColor);
    }

    public static void drawPill(
        GuiGraphicsExtractor g,
        Font font,
        int x,
        int y,
        int w,
        int h,
        String label,
        int fillColor,
        int borderColor,
        int textColor
    ) {
        drawBox(g, x, y, w, h, fillColor, borderColor);
        int textX = x + (w - font.width(label)) / 2;
        int textY = y + (h - font.lineHeight) / 2 + 1;
        g.text(font, label, textX, textY, textColor, false);
    }

    public static int drawBadge(
        GuiGraphicsExtractor g,
        Font font,
        int x,
        int y,
        String label,
        int accentColor
    ) {
        int padX = 4;
        int w = font.width(label) + padX * 2;
        int h = 12;
        int bg = withAlpha(accentColor, 0x34);
        g.fill(x, y, x + w, y + h, bg);
        g.text(font, label, x + padX, y + 2, accentColor, false);
        return w;
    }

    public static String truncate(Font font, String text, int maxWidth) {
        if (text == null) return "";
        if (maxWidth <= 0) return "";
        if (font.width(text) <= maxWidth) return text;
        if (maxWidth <= 8) return font.plainSubstrByWidth(text, maxWidth);
        String ellipsis = "...";
        int ellW = font.width(ellipsis);
        String trimmed = font.plainSubstrByWidth(text, Math.max(0, maxWidth - ellW));
        return trimmed + ellipsis;
    }

    /**
     * Draws a crisp pixel chevron (right when collapsed, down when expanded) inside a 7x7 box.
     */
    public static void drawChevron(GuiGraphicsExtractor g, int x, int y, boolean expanded, int color) {
        if (expanded) {
            // Down-pointing chevron (7x4)
            g.fill(x, y + 1, x + 7, y + 2, color);
            g.fill(x + 1, y + 2, x + 6, y + 3, color);
            g.fill(x + 2, y + 3, x + 5, y + 4, color);
            g.fill(x + 3, y + 4, x + 4, y + 5, color);
        } else {
            // Right-pointing chevron (4x7)
            g.fill(x + 1, y, x + 2, y + 7, color);
            g.fill(x + 2, y + 1, x + 3, y + 6, color);
            g.fill(x + 3, y + 2, x + 4, y + 5, color);
            g.fill(x + 4, y + 3, x + 5, y + 4, color);
        }
    }

    /**
     * Draws a crisp 10x10 pixel-art circular refresh icon centered in a square button.
     */
    public static void drawRefreshIcon(GuiGraphicsExtractor g, int cx, int cy, int color) {
        int ox = cx - 5;
        int oy = cy - 5;
        // Top arc
        g.fill(ox + 3, oy + 1, ox + 8, oy + 2, color);
        g.fill(ox + 2, oy + 2, ox + 3, oy + 3, color);
        // Left arc
        g.fill(ox + 1, oy + 3, ox + 2, oy + 7, color);
        // Bottom arc
        g.fill(ox + 2, oy + 7, ox + 3, oy + 8, color);
        g.fill(ox + 3, oy + 8, ox + 7, oy + 9, color);
        g.fill(ox + 7, oy + 7, ox + 8, oy + 8, color);
        // Arrowhead on top-right
        g.fill(ox + 7, oy, ox + 8, oy + 4, color);
        g.fill(ox + 8, oy + 1, ox + 9, oy + 4, color);
        g.fill(ox + 6, oy + 3, ox + 9, oy + 4, color);
    }

    /**
     * Draws a crisp 9x9 pixel-art gear/settings icon centered at (cx, cy).
     */
    public static void drawSettingsIcon(GuiGraphicsExtractor g, int cx, int cy, int color) {
        int ox = cx - 4;
        int oy = cy - 4;
        // Cardinal teeth
        g.fill(ox + 4, oy, ox + 5, oy + 2, color);
        g.fill(ox + 4, oy + 7, ox + 5, oy + 9, color);
        g.fill(ox, oy + 4, ox + 2, oy + 5, color);
        g.fill(ox + 7, oy + 4, ox + 9, oy + 5, color);
        // Diagonal teeth
        g.fill(ox + 1, oy + 1, ox + 3, oy + 3, color);
        g.fill(ox + 6, oy + 1, ox + 8, oy + 3, color);
        g.fill(ox + 1, oy + 6, ox + 3, oy + 8, color);
        g.fill(ox + 6, oy + 6, ox + 8, oy + 8, color);
        // Ring body with 3x3 hollow center
        g.fill(ox + 2, oy + 1, ox + 7, oy + 3, color);
        g.fill(ox + 2, oy + 6, ox + 7, oy + 8, color);
        g.fill(ox + 1, oy + 2, ox + 3, oy + 7, color);
        g.fill(ox + 6, oy + 2, ox + 8, oy + 7, color);
    }

    /**
     * Draws a crisp 9x9 pixel-art diagonal paintbrush icon centered at (cx, cy).
     */
    public static void drawPaintBrushIcon(GuiGraphicsExtractor g, int cx, int cy, int color) {
        int ox = cx - 4;
        int oy = cy - 4;
        // Angled handle (top-right to center)
        g.fill(ox + 7, oy, ox + 9, oy + 1, color);
        g.fill(ox + 6, oy + 1, ox + 8, oy + 2, color);
        g.fill(ox + 5, oy + 2, ox + 7, oy + 3, color);
        g.fill(ox + 4, oy + 3, ox + 6, oy + 4, color);
        g.fill(ox + 3, oy + 4, ox + 5, oy + 5, color);
        // Flared bristle head (bottom-left)
        g.fill(ox + 2, oy + 5, ox + 5, oy + 6, color);
        g.fill(ox + 1, oy + 6, ox + 5, oy + 7, color);
        g.fill(ox + 1, oy + 7, ox + 4, oy + 8, color);
        g.fill(ox, oy + 8, ox + 2, oy + 9, color);
    }
}
