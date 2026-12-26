package dev.skyhub.ui;

import dev.skyhub.config.SkyHubConfig;
import dev.skyhub.model.ModCatalog;
import dev.skyhub.registry.SkyHubRegistry;
import dev.uniconfig.runtime.ModEntry;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * SkyHub Mods management screen opened from SkyHub Settings (/skyhub settings) or /skyhub mods.
 * Allows toggling individual mods ON/OFF in SkyHub (replacing the old hardcoded whitelist)
 * and starring favorite mods so they stay pinned to the top of mod lists.
 */
public final class SkyHubModsScreen extends Screen {
    private static final int MAX_LIST_WIDTH = 360;
    private static final int ROW_H = 26;
    private static final int ROW_CARD_H = 24;
    private static final int STAR_W = 20;
    private static final int STAR_H = 18;
    private static final int TOGGLE_W = 44;
    private static final int TOGGLE_H = 18;
    private static final int BUTTON_H = 20;
    private static final int FOOTER_GAP = 6;
    private static final int STAR_GOLD = 0xFFFBBF24;

    private final Screen parent;

    private EditBox searchBox;
    private Button enableAllButton;
    private Button disableAllButton;

    private List<ModEntry> allMods = List.of();
    private List<ModEntry> filteredMods = List.of();
    private double listScroll = 0.0;

    private int listX, listY, listW, listH;

    public SkyHubModsScreen(Screen parent) {
        super(Component.translatable("skyhub.mods.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        SkyHubRegistry.INSTANCE.ensureInitialized();
        SkyHubConfig cfg = SkyHubConfig.get();

        // Snapshot sorted mod order on open so rows don't jump while clicking stars/toggles
        List<ModEntry> sorted = new ArrayList<>(SkyHubRegistry.INSTANCE.mods());
        sorted.sort(Comparator
            .comparing((ModEntry m) -> !cfg.isModFavorite(m.modId()))
            .thenComparing((ModEntry m) -> !cfg.isModEnabled(m.modId()))
            .thenComparing((ModEntry m) -> m.settingCount() == 0 && m.hudWidgetCount() == 0)
            .thenComparingInt(m -> ModCatalog.sortPriority(m.modId()))
            .thenComparing(ModEntry::displayName, String.CASE_INSENSITIVE_ORDER));
        allMods = List.copyOf(sorted);

        computeLayout();

        String prevQuery = searchBox != null ? searchBox.getValue() : "";
        searchBox = new EditBox(font, listX, 38, listW, 20, Component.translatable("skyhub.mods.search"));
        searchBox.setMaxLength(100);
        searchBox.setValue(prevQuery);
        searchBox.setHint(Component.translatable("skyhub.mods.search"));
        searchBox.setResponder(q -> {
            listScroll = 0.0;
            rebuildFilteredList();
        });
        addRenderableWidget(searchBox);

        int footerY = height - 28;
        int btnW = (listW - FOOTER_GAP * 2) / 3;
        int doneW = listW - btnW * 2 - FOOTER_GAP * 2;

        enableAllButton = addRenderableWidget(Button.builder(
            Component.translatable("skyhub.mods.enable_all"),
            btn -> {
                SkyHubConfig c = SkyHubConfig.get();
                for (ModEntry m : filteredMods) {
                    c.setModEnabled(m.modId(), true);
                }
                SkyHubConfig.save();
            }
        ).bounds(listX, footerY, btnW, BUTTON_H).build());

        disableAllButton = addRenderableWidget(Button.builder(
            Component.translatable("skyhub.mods.disable_all"),
            btn -> {
                SkyHubConfig c = SkyHubConfig.get();
                for (ModEntry m : filteredMods) {
                    c.setModEnabled(m.modId(), false);
                }
                SkyHubConfig.save();
            }
        ).bounds(listX + btnW + FOOTER_GAP, footerY, btnW, BUTTON_H).build());

        addRenderableWidget(Button.builder(
            CommonComponents.GUI_DONE,
            btn -> onClose()
        ).bounds(listX + (btnW + FOOTER_GAP) * 2, footerY, doneW, BUTTON_H).build());

        rebuildFilteredList();
    }

    private void computeLayout() {
        listW = Math.max(240, Math.min(MAX_LIST_WIDTH, width - 32));
        listX = (width - listW) / 2;
        listY = 66;
        listH = Math.max(72, height - listY - 38);
    }

    private boolean isSearching() {
        return searchBox != null && !searchBox.getValue().trim().isEmpty();
    }

    private void rebuildFilteredList() {
        String q = searchBox != null ? searchBox.getValue().trim().toLowerCase(Locale.ROOT) : "";
        if (q.isEmpty()) {
            filteredMods = allMods;
        } else {
            List<ModEntry> out = new ArrayList<>();
            for (ModEntry m : allMods) {
                if (m.displayName().toLowerCase(Locale.ROOT).contains(q)
                    || m.modId().toLowerCase(Locale.ROOT).contains(q)
                    || ModCatalog.shortLabel(m.modId(), m.displayName()).toLowerCase(Locale.ROOT).contains(q)) {
                    out.add(m);
                }
            }
            filteredMods = out;
        }
        if (enableAllButton != null) {
            enableAllButton.setMessage(Component.translatable(
                q.isEmpty() ? "skyhub.mods.enable_all" : "skyhub.mods.enable_shown"));
        }
        if (disableAllButton != null) {
            disableAllButton.setMessage(Component.translatable(
                q.isEmpty() ? "skyhub.mods.disable_all" : "skyhub.mods.disable_shown"));
        }
        clampScroll();
    }

    private void clampScroll() {
        int contentH = filteredMods.size() * ROW_H + 8;
        int maxScroll = Math.max(0, contentH - listH);
        listScroll = Math.max(0.0, Math.min(maxScroll, listScroll));
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractBackground(g, mouseX, mouseY, partialTick);
        g.fill(0, 0, width, height, SkyHubTheme.BACKDROP);
        SkyHubTheme.drawFrame(g, listX - 7, 3, listW + 14, height - 6);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        computeLayout();
        super.extractRenderState(g, mouseX, mouseY, partialTick);

        SkyHubConfig cfg = SkyHubConfig.get();
        int total = allMods.size();
        int enabledCount = 0;
        int favCount = 0;
        for (ModEntry m : allMods) {
            if (cfg.isModEnabled(m.modId())) enabledCount++;
            if (cfg.isModFavorite(m.modId())) favCount++;
        }

        SkyHubTheme.drawIcon(g, listX, 9, 22);
        g.text(font, title, listX + 28, 10, SkyHubTheme.TEXT_PRIMARY, true);
        g.text(font, "Choose which mods appear in SkyHub", listX + 28, 22, SkyHubTheme.TEXT_SECONDARY, false);
        String summary = enabledCount + " / " + total + " enabled"
            + (favCount > 0 ? "  \u00B7  " + favCount + " favorited" : "");
        g.text(font, summary, listX + listW - font.width(summary), 10, SkyHubTheme.ACCENT_CYAN, false);
        enableAllButton.active = filteredMods.stream().anyMatch(m -> !cfg.isModEnabled(m.modId()));
        disableAllButton.active = filteredMods.stream().anyMatch(m -> cfg.isModEnabled(m.modId()));

        // List container frame
        SkyHubTheme.drawBox(g, listX, listY, listW, listH, SkyHubTheme.SIDEBAR_BG, SkyHubTheme.BORDER_SUBTLE);

        g.enableScissor(listX + 1, listY + 1, listX + listW - 1, listY + listH - 1);

        int contentH = filteredMods.size() * ROW_H + 8;
        boolean hasScrollbar = contentH > listH;
        int rowX = listX + 5;
        int rowW = listW - 10 - (hasScrollbar ? 6 : 0);

        ModEntry hoveredMod = null;
        boolean hoveredStar = false;

        if (filteredMods.isEmpty()) {
            g.centeredText(
                font,
                isSearching() ? "No mods matched your search." : "No configurable mods found.",
                listX + listW / 2,
                listY + listH / 2 - 4,
                SkyHubTheme.TEXT_MUTED
            );
        } else {
            int y = listY + 4 - (int) listScroll;
            for (ModEntry mod : filteredMods) {
                if (y + ROW_CARD_H >= listY && y <= listY + listH) {
                    boolean enabled = cfg.isModEnabled(mod.modId());
                    boolean favorite = cfg.isModFavorite(mod.modId());
                    boolean inListViewport = mouseY >= listY + 1 && mouseY < listY + listH - 1;
                    boolean rowHovered = inListViewport
                        && mouseX >= rowX && mouseX < rowX + rowW
                        && mouseY >= y && mouseY < y + ROW_CARD_H;

                    int starX = rowX + 4;
                    int starY = y + (ROW_CARD_H - STAR_H) / 2;
                    boolean starHov = rowHovered
                        && mouseX >= starX && mouseX < starX + STAR_W
                        && mouseY >= starY && mouseY < starY + STAR_H;

                    int toggleX = rowX + rowW - 4 - TOGGLE_W;
                    int toggleY = y + (ROW_CARD_H - TOGGLE_H) / 2;
                    boolean toggleHov = rowHovered
                        && mouseX >= toggleX && mouseX < toggleX + TOGGLE_W
                        && mouseY >= toggleY && mouseY < toggleY + TOGGLE_H;

                    if (rowHovered) {
                        hoveredMod = mod;
                        hoveredStar = starHov;
                    }

                    int rowBg = rowHovered
                        ? SkyHubTheme.CARD_HOVER
                        : (enabled ? SkyHubTheme.CARD_BG : SkyHubTheme.SIDEBAR_BG);
                    g.fill(rowX, y, rowX + rowW, y + ROW_CARD_H, rowBg);
                    if (starHov) g.fill(starX, starY, starX + STAR_W, starY + STAR_H, SkyHubTheme.CARD_SELECTED);
                    int starColor = favorite
                        ? STAR_GOLD
                        : (starHov ? SkyHubTheme.ACCENT_AMBER : SkyHubTheme.TEXT_MUTED);
                    String starGlyph = favorite ? "\u2605" : "\u2606";
                    g.centeredText(font, starGlyph, starX + STAR_W / 2, starY + 5, starColor);

                    // 2. Mod accent bar
                    int accentX = starX + STAR_W + 5;
                    int accentColor = enabled
                        ? ModCatalog.accentColor(mod.modId())
                        : SkyHubTheme.withAlpha(ModCatalog.accentColor(mod.modId()), 0x55);
                    g.fill(accentX, y + 4, accentX + 3, y + ROW_CARD_H - 4, accentColor);

                    // 3. Right-side ON/OFF toggle pill
                    int toggleBg = enabled ? SkyHubTheme.ACCENT_GREEN_BG : SkyHubTheme.PANEL_BG;
                    int toggleBorder = enabled
                        ? SkyHubTheme.ACCENT_GREEN
                        : (toggleHov ? SkyHubTheme.ACCENT_RED : SkyHubTheme.BORDER_SUBTLE);
                    int toggleText = enabled
                        ? SkyHubTheme.ACCENT_GREEN
                        : (toggleHov ? SkyHubTheme.TEXT_SECONDARY : SkyHubTheme.TEXT_MUTED);
                    SkyHubTheme.drawPill(
                        g, font, toggleX, toggleY, TOGGLE_W, TOGGLE_H,
                        enabled ? "ON" : "OFF",
                        toggleBg, toggleBorder, toggleText
                    );

                    // 4. Compact metadata tag right before the toggle button
                    String meta = buildModSummary(mod);
                    int metaW = font.width(meta);
                    int nameX = accentX + 7;
                    int availForNameAndMeta = toggleX - 8 - nameX;
                    boolean showMeta = !meta.isEmpty() && availForNameAndMeta > metaW + 76;
                    if (showMeta) {
                        g.text(font, meta, toggleX - 8 - metaW, y + 8, SkyHubTheme.TEXT_MUTED, false);
                    }

                    // 5. Mod display name
                    int maxNameW = Math.max(36, availForNameAndMeta - (showMeta ? metaW + 10 : 0));
                    String drawnName = SkyHubTheme.truncate(font, mod.displayName(), maxNameW);
                    g.text(
                        font,
                        drawnName,
                        nameX,
                        y + 8,
                        enabled ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_MUTED,
                        enabled
                    );
                }
                y += ROW_H;
            }
        }

        SkyHubTheme.drawScrollThumb(g, listX + listW - 5, listY + 1, listH - 2, contentH - 2, listScroll);
        g.disableScissor();

        // Tooltips
        if (hoveredMod != null) {
            boolean enabled = cfg.isModEnabled(hoveredMod.modId());
            boolean favorite = cfg.isModFavorite(hoveredMod.modId());
            if (hoveredStar) {
                g.setComponentTooltipForNextFrame(font, List.of(
                    Component.literal(favorite ? "Unfavorite " + hoveredMod.displayName() : "Favorite " + hoveredMod.displayName()),
                    Component.literal("Favorited mods stay pinned to the top of SkyHub mod lists.")
                ), mouseX, mouseY);
            } else {
                List<Component> tip = new ArrayList<>();
                String titleLine = hoveredMod.displayName()
                    + (hoveredMod.version().isEmpty() ? "" : " (" + hoveredMod.version() + ")");
                tip.add(Component.literal(titleLine));
                tip.add(Component.literal("ID: " + hoveredMod.modId() + "  \u00B7  " + hoveredMod.adapterName()));
                if (!hoveredMod.statusDetail().isBlank()) {
                    tip.add(Component.literal(hoveredMod.statusDetail()));
                }
                tip.add(Component.literal(enabled ? "Click to hide from SkyHub" : "Click to show in SkyHub"));
                g.setComponentTooltipForNextFrame(font, tip, mouseX, mouseY);
            }
        }
    }

    private static String buildModSummary(ModEntry mod) {
        int s = mod.settingCount();
        int h = mod.hudWidgetCount();
        if (s > 0 && h > 0) {
            return s + " settings \u00B7 " + h + (h == 1 ? " HUD" : " HUDs");
        }
        if (s > 0) {
            return s + (s == 1 ? " setting" : " settings");
        }
        if (h > 0) {
            return h + (h == 1 ? " HUD" : " HUDs");
        }
        return mod.hasNativeMenu() ? "Native Menu" : "";
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            double mx = event.x();
            double my = event.y();
            if (mx >= listX + 1 && mx < listX + listW - 1 && my >= listY + 1 && my < listY + listH - 1) {
                int contentH = filteredMods.size() * ROW_H + 8;
                boolean hasScrollbar = contentH > listH;
                int rowX = listX + 5;
                int rowW = listW - 10 - (hasScrollbar ? 6 : 0);

                int y = listY + 4 - (int) listScroll;
                SkyHubConfig cfg = SkyHubConfig.get();
                for (ModEntry mod : filteredMods) {
                    if (my >= y && my < y + ROW_CARD_H && mx >= rowX && mx < rowX + rowW) {
                        int starX = rowX + 4;
                        int starY = y + (ROW_CARD_H - STAR_H) / 2;
                        if (mx >= starX && mx < starX + STAR_W && my >= starY && my < starY + STAR_H) {
                            cfg.toggleModFavorite(mod.modId());
                            SkyHubConfig.save();
                            return true;
                        }
                        cfg.toggleModEnabled(mod.modId());
                        SkyHubConfig.save();
                        return true;
                    }
                    y += ROW_H;
                }
            }
        }
        return super.mouseClicked(event, isDoubleClick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= listX && mouseX <= listX + listW && mouseY >= listY && mouseY <= listY + listH) {
            listScroll -= scrollY * 26.0;
            clampScroll();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == InputConstants.KEY_ESCAPE && isSearching()) {
            searchBox.setValue("");
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (searchBox != null && !searchBox.isFocused()) {
            setFocused(searchBox);
        }
        return super.charTyped(event);
    }

    @Override
    public void onClose() {
        SkyHubConfig.save();
        minecraft.gui.setScreen(parent);
    }
}
