package dev.skyhub.ui;

import dev.skyhub.SkyHubClient;
import dev.skyhub.config.CustomMenuManager;
import dev.skyhub.config.SkyHubConfig;
import dev.skyhub.model.ModCatalog;
import dev.skyhub.model.ModEntry;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.registry.FuzzySearchIndex;
import dev.skyhub.registry.UnifiedRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Phase 1 Core UI: iPad-Settings-style Unified Mod Hub with recursive collapsible sections,
 * Global Fuzzy Search, Direct Inline Controls, and By Type / By Mod sidebar switching.
 */
public final class SkyHubScreen extends Screen {
    private static final int MARGIN = 14;
    private static final int HEADER_H = 42;
    private static final int FOOTER_H = 22;
    private static final int SIDEBAR_W = 184;
    private static final int SIDEBAR_ROW_H = 24;
    private static final int DETAIL_BANNER_H = 34;
    private static final int DROPDOWN_ROW_H = 20;
    private static final int DROPDOWN_MAX_VISIBLE = 12;

    private final Screen parent;
    private EditBox searchBox;

    // Inline string editor state
    private SettingEntry editingStringEntry;
    private EditBox inlineStringBox;

    // Header brand dropdown state (always defaults to null = "SKYHUB" on open)
    private String scopedModId = null;
    private boolean modDropdownOpen = false;
    private double modDropdownScroll = 0;

    // Selection state (onlySkyBlockMods and customMenuFile live in SkyHubConfig)
    private String selectedCustomSectionId = null;
    private String selectedScopedCategory = null;

    // Collapsible section state
    private final Set<String> expandedSections = new HashSet<>();
    private List<SettingTreeBuilder.SectionNode> sectionRoots = List.of();
    private List<SettingTreeBuilder.VisibleRow> visibleRows = List.of();
    private int totalRowsHeight = 0;

    // Scroll state
    private double sidebarScroll = 0;
    private double listScroll = 0;

    // Cached sidebar & search data
    private CustomMenuManager.LoadedMenu activeCustomMenu = null;
    private List<CustomMenuManager.EvaluatedSection> customSections = List.of();
    private Set<String> hiddenSettingIds = Set.of();
    private List<ModEntry> visibleMods = List.of();
    private List<ModCategoryBucket> visibleScopedCategories = List.of();
    private int scopedTotalSettings = 0;
    private List<SettingEntry> filteredSettings = List.of();

    // Slider dragging state
    private SettingEntry draggingSliderEntry = null;
    private int draggingSliderX = 0;
    private int draggingSliderW = 1;

    // Toast feedback
    private String toastMessage = "";
    private long toastExpiresAt = 0L;

    // Layout rects
    private int panelX, panelY, panelW, panelH;
    private int bodyY, bodyH;
    private int sidebarListY, sidebarListH;
    private int contentX, contentW;
    private int listY, listH;

    // Header button hitboxes
    private int brandDropX, brandDropW;
    private int btnRefreshX, btnRefreshSize;

    private record ModCategoryBucket(String name, int count) {}

    public SkyHubScreen(Screen parent) {
        super(Component.translatable("skyhub.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        UnifiedRegistry.getInstance().ensureInitialized();
        computeLayout();

        String prevQuery = searchBox != null ? searchBox.getValue() : "";
        int searchX = contentX + 8;
        int searchW = Math.max(140, btnRefreshX - searchX - 8);
        int searchY = panelY + 11;

        searchBox = new EditBox(font, searchX, searchY, searchW, 20, Component.translatable("skyhub.search.placeholder"));
        searchBox.setMaxLength(120);
        searchBox.setValue(prevQuery);
        searchBox.setHint(Component.translatable("skyhub.search.placeholder"));
        searchBox.setResponder(q -> {
            listScroll = 0;
            rebuildFilteredViews(false);
        });
        addRenderableWidget(searchBox);
        setInitialFocus(searchBox);

        rebuildFilteredViews(true);
    }

    private void computeLayout() {
        panelX = MARGIN;
        panelY = MARGIN;
        panelW = Math.max(460, width - MARGIN * 2);
        panelH = Math.max(260, height - MARGIN * 2);

        bodyY = panelY + HEADER_H;
        bodyH = panelH - HEADER_H - FOOTER_H;
        sidebarListY = bodyY + 1;
        sidebarListH = Math.max(40, bodyH - 1);
        contentX = panelX + SIDEBAR_W;
        contentW = panelW - SIDEBAR_W;

        // Left-aligned header brand/mod dropdown
        brandDropX = panelX + 8;
        brandDropW = SIDEBAR_W - 16;

        // Right-aligned header control: [20x20 Square Reload]
        int right = panelX + panelW - 10;
        btnRefreshSize = 20;
        btnRefreshX = right - btnRefreshSize;
    }

    private boolean isScopedToMod() {
        return scopedModId != null;
    }

    private boolean isSearching() {
        return searchBox != null && !searchBox.getValue().trim().isEmpty();
    }

    private CustomMenuManager.EvaluatedSection findSelectedCustomSection() {
        if (customSections.isEmpty()) return null;
        for (CustomMenuManager.EvaluatedSection s : customSections) {
            if (s.id().equals(selectedCustomSectionId)) return s;
        }
        return customSections.getFirst();
    }

    private boolean isViewingWarningsSection() {
        if (isScopedToMod() || isSearching()) return false;
        CustomMenuManager.EvaluatedSection sec = findSelectedCustomSection();
        return sec != null && sec.isWarnings();
    }

    private void rebuildFilteredViews(boolean resetExpansion) {
        UnifiedRegistry reg = UnifiedRegistry.getInstance();
        SkyHubConfig cfg = SkyHubConfig.get();

        activeCustomMenu = cfg.hasCustomMenu()
            ? CustomMenuManager.getInstance().findByFileName(cfg.customMenuFile())
            : null;

        // Build visible mods list (enabled mods only, favorited mods pinned to top)
        List<ModEntry> modsOut = new ArrayList<>();
        for (ModEntry m : reg.mods()) {
            if (!cfg.isModEnabled(m.modId())) continue;
            modsOut.add(m);
        }
        modsOut.sort(Comparator
            .comparing((ModEntry m) -> !cfg.isModFavorite(m.modId()))
            .thenComparing((ModEntry m) -> m.settingCount() == 0 && m.hudWidgetCount() == 0)
            .thenComparingInt(ModEntry::sortPriority)
            .thenComparing(ModEntry::displayName, String.CASE_INSENSITIVE_ORDER));
        visibleMods = modsOut;

        if (scopedModId != null && visibleMods.stream().noneMatch(m -> m.modId().equals(scopedModId))) {
            scopedModId = null;
        }

        // Collect all enabled-mod settings once
        List<SettingEntry> scopedSettings = new ArrayList<>();
        for (SettingEntry s : reg.settings()) {
            if (!cfg.isModEnabled(s.modId())) continue;
            scopedSettings.add(s);
        }
        scopedTotalSettings = scopedSettings.size();

        String query = searchBox != null ? searchBox.getValue().trim() : "";
        boolean searching = !query.isEmpty();

        if (isScopedToMod()) {
            customSections = List.of();
            hiddenSettingIds = Set.of();
            List<SettingEntry> modSettings = new ArrayList<>();
            Map<String, Integer> catCounts = new LinkedHashMap<>();
            for (SettingEntry s : scopedSettings) {
                if (!scopedModId.equals(s.modId())) continue;
                modSettings.add(s);
                String catName = (s.category() != null && !s.category().isBlank()) ? s.category().trim() : "General";
                catCounts.merge(catName, 1, Integer::sum);
            }

            List<ModCategoryBucket> modCats = new ArrayList<>();
            if (catCounts.size() > 1) {
                modCats.add(new ModCategoryBucket("All Settings", modSettings.size()));
            }
            // Preserve the mod's native top-level category order (from LinkedHashMap)
            catCounts.forEach((catName, count) -> modCats.add(new ModCategoryBucket(catName, count)));
            visibleScopedCategories = modCats;

            if (selectedScopedCategory == null
                || visibleScopedCategories.stream().noneMatch(b -> b.name().equals(selectedScopedCategory))) {
                selectedScopedCategory = visibleScopedCategories.isEmpty() ? null : visibleScopedCategories.getFirst().name();
            }

            if (searching) {
                filteredSettings = reg.search(new FuzzySearchIndex.FilterOptions(
                    query, scopedModId, cfg::isModEnabled, cfg.favoriteMods()));
                sectionRoots = SettingTreeBuilder.buildTree(filteredSettings, false, (String) null);
            } else {
                List<SettingEntry> chosen = new ArrayList<>();
                boolean allCats = selectedScopedCategory == null || "All Settings".equals(selectedScopedCategory);
                for (SettingEntry s : modSettings) {
                    String catName = (s.category() != null && !s.category().isBlank()) ? s.category().trim() : "General";
                    if (allCats || catName.equals(selectedScopedCategory)) {
                        chosen.add(s);
                    }
                }
                filteredSettings = chosen;
                // Skip the redundant top-level category header when a single native category is selected
                String redundantPrefix = allCats ? null : selectedScopedCategory;
                sectionRoots = SettingTreeBuilder.buildTree(filteredSettings, false, redundantPrefix);
            }
        } else {
            visibleScopedCategories = List.of();
            var baseLayout = activeCustomMenu != null
                ? activeCustomMenu.layout()
                : CustomMenuManager.defaultLayout();
            var layoutToUse = CustomMenuManager.applyOverrides(baseLayout, cfg.moduleOverrides());
            CustomMenuManager.EvaluationResult eval = CustomMenuManager.evaluateFull(
                layoutToUse, scopedSettings, visibleMods, CustomMenuManager.isDebugLaunch()
            );
            hiddenSettingIds = eval.hiddenSettingIds();
            List<CustomMenuManager.EvaluatedSection> evaluated = eval.sections();
            if (activeCustomMenu == null) {
                List<CustomMenuManager.EvaluatedSection> nonEmpty = new ArrayList<>();
                for (CustomMenuManager.EvaluatedSection sec : evaluated) {
                    if ("mod_settings".equals(sec.id()) || sec.isWarnings() || !sec.entries().isEmpty()) {
                        nonEmpty.add(sec);
                    }
                }
                customSections = nonEmpty;
            } else {
                customSections = evaluated;
            }
            if (selectedCustomSectionId == null || customSections.stream().noneMatch(s -> s.id().equals(selectedCustomSectionId))) {
                selectedCustomSectionId = customSections.isEmpty() ? null : customSections.getFirst().id();
            }

            if (searching) {
                List<SettingEntry> rawMatches = reg.search(new FuzzySearchIndex.FilterOptions(
                    query, null, cfg::isModEnabled, cfg.favoriteMods()));
                if (!hiddenSettingIds.isEmpty()) {
                    filteredSettings = rawMatches.stream().filter(s -> !hiddenSettingIds.contains(s.id())).toList();
                } else {
                    filteredSettings = rawMatches;
                }
                sectionRoots = SettingTreeBuilder.buildTree(filteredSettings, true, (String) null);
            } else {
                CustomMenuManager.EvaluatedSection activeSec = findSelectedCustomSection();
                filteredSettings = activeSec != null ? activeSec.entries() : List.of();
                sectionRoots = activeSec != null ? activeSec.roots() : List.of();
            }
        }

        if (resetExpansion) {
            expandedSections.clear();
            // iPad-style smart initial expansion: expand top-level when concise (<= 3), collapse when many
            if (sectionRoots.size() <= 3) {
                for (SettingTreeBuilder.SectionNode root : sectionRoots) {
                    expandedSections.add(root.key());
                }
            }
        }

        rebuildVisibleRows();
    }

    private void rebuildVisibleRows() {
        visibleRows = SettingTreeBuilder.flatten(sectionRoots, expandedSections, isSearching());
        int total = 10;
        for (SettingTreeBuilder.VisibleRow row : visibleRows) {
            total += row.height();
            if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr && hdr.depth() == 0) {
                total += 4; // subtle iPad section breathing room
            } else if (row instanceof SettingTreeBuilder.SettingItemRow item && item.lastInGroup()) {
                total += 4;
            } else if (row instanceof SettingTreeBuilder.NoticeItemRow notice && notice.lastInGroup()) {
                total += 4;
            }
        }
        totalRowsHeight = total;
        clampScrolls();
    }

    private boolean areAllSectionsExpanded() {
        if (sectionRoots.isEmpty()) return false;
        Set<String> allKeys = new HashSet<>();
        for (SettingTreeBuilder.SectionNode root : sectionRoots) {
            collectAllKeys(root, allKeys);
        }
        return !allKeys.isEmpty() && expandedSections.containsAll(allKeys);
    }

    private void expandAllSections() {
        for (SettingTreeBuilder.SectionNode root : sectionRoots) {
            collectAllKeys(root, expandedSections);
        }
        rebuildVisibleRows();
    }

    private void collapseAllSections() {
        expandedSections.clear();
        listScroll = 0;
        rebuildVisibleRows();
    }

    private boolean hasCollapsibleSections() {
        for (SettingTreeBuilder.SectionNode root : sectionRoots) {
            if (!root.hideHeader() || !root.children().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void collectAllKeys(SettingTreeBuilder.SectionNode node, Set<String> out) {
        if (!node.hideHeader()) {
            out.add(node.key());
        }
        for (SettingTreeBuilder.SectionNode child : node.children().values()) {
            collectAllKeys(child, out);
        }
    }

    private void clampScrolls() {
        int contentHeight;
        if (isScopedToMod()) {
            contentHeight = visibleScopedCategories.size() * SIDEBAR_ROW_H;
            if (visibleScopedCategories.size() > 1 && "All Settings".equals(visibleScopedCategories.getFirst().name())) {
                contentHeight += 5;
            }
        } else {
            contentHeight = customSections.size() * SIDEBAR_ROW_H;
            for (int i = 0; i < customSections.size() - 1; i++) {
                if (customSections.get(i).dividerAfter()) {
                    contentHeight += 5;
                }
            }
        }
        int maxSide = Math.max(0, contentHeight - sidebarListH + 16);
        sidebarScroll = Math.max(0, Math.min(maxSide, sidebarScroll));

        int availListH = Math.max(40, bodyH - DETAIL_BANNER_H);
        int maxList = Math.max(0, totalRowsHeight - availListH + 12);
        listScroll = Math.max(0, Math.min(maxList, listScroll));

        int totalDropdownItems = 1 + visibleMods.size();
        int maxDropScroll = Math.max(0, (totalDropdownItems - DROPDOWN_MAX_VISIBLE) * DROPDOWN_ROW_H);
        modDropdownScroll = Math.max(0, Math.min(maxDropScroll, modDropdownScroll));
    }

    private void showToast(String message) {
        this.toastMessage = message;
        this.toastExpiresAt = System.currentTimeMillis() + 2500L;
    }

    private void closeInlineStringEditor(boolean commit) {
        if (editingStringEntry != null && inlineStringBox != null) {
            if (commit) {
                if (editingStringEntry.setString(inlineStringBox.getValue())) {
                    showToast("Saved " + editingStringEntry.name() + " (" + editingStringEntry.modName() + ")");
                }
            }
            removeWidget(inlineStringBox);
        }
        editingStringEntry = null;
        inlineStringBox = null;
    }

    private void openInlineStringEditor(SettingEntry entry, int x, int y, int w) {
        closeInlineStringEditor(true);
        editingStringEntry = entry;
        inlineStringBox = new EditBox(font, x, y, w, 18, Component.literal(entry.name()));
        inlineStringBox.setMaxLength(256);
        inlineStringBox.setValue(entry.getStringValue());
        addRenderableWidget(inlineStringBox);
        setFocused(inlineStringBox);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, SkyHubTheme.BACKDROP);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        computeLayout();
        extractBackground(g, mouseX, mouseY, partialTick);

        // Main outer frame
        SkyHubTheme.drawBox(g, panelX, panelY, panelW, panelH, SkyHubTheme.PANEL_BG, SkyHubTheme.BORDER_SUBTLE);

        // Header bar
        g.fill(panelX + 1, panelY + 1, panelX + panelW - 1, bodyY, SkyHubTheme.SIDEBAR_BG);
        g.horizontalLine(panelX, panelX + panelW - 1, bodyY, SkyHubTheme.BORDER_SUBTLE);

        // Header brand / mod switcher dropdown ("SKYHUB v" by default, or selected mod)
        int pillY = panelY + 11;
        ModEntry scopedMod = isScopedToMod() ? UnifiedRegistry.getInstance().mod(scopedModId) : null;
        boolean brandHovered = mouseX >= brandDropX && mouseX <= brandDropX + brandDropW
            && mouseY >= pillY && mouseY <= pillY + 20;
        int brandAccent = scopedMod != null ? scopedMod.accentColor() : SkyHubTheme.ACCENT_CYAN;
        SkyHubTheme.drawBox(
            g, brandDropX, pillY, brandDropW, 20,
            (modDropdownOpen || brandHovered) ? SkyHubTheme.CARD_HOVER : SkyHubTheme.CARD_BG,
            (modDropdownOpen || brandHovered) ? brandAccent : SkyHubTheme.BORDER_SUBTLE
        );
        g.fill(brandDropX + 1, pillY + 2, brandDropX + 4, pillY + 18, brandAccent);
        String brandText = scopedMod != null ? scopedMod.displayName() : "SKYHUB";
        boolean brandFav = scopedMod != null && SkyHubConfig.get().isModFavorite(scopedMod.modId());
        String arrow = modDropdownOpen ? "\u25B4" : "\u25BE";
        int arrowW = font.width(arrow);
        g.text(font, arrow, brandDropX + brandDropW - 6 - arrowW, pillY + 6,
            (modDropdownOpen || brandHovered) ? brandAccent : SkyHubTheme.TEXT_MUTED, false);
        int textStartX = brandDropX + 9;
        if (brandFav) {
            String star = "\u2605";
            g.text(font, star, textStartX, pillY + 6, SkyHubTheme.ACCENT_AMBER, false);
            textStartX += font.width(star) + 3;
        }
        int maxBrandW = Math.max(40, brandDropX + brandDropW - 9 - arrowW - textStartX);
        String drawnBrand = SkyHubTheme.truncate(font, brandText, maxBrandW);
        g.text(font, drawnBrand, textStartX, pillY + 6,
            scopedMod != null ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.ACCENT_CYAN, true);
        if (scopedMod == null) {
            String ver = skyHubVersionLabel();
            if (!ver.isEmpty()) {
                int brandW = font.width(drawnBrand);
                int verAvail = maxBrandW - brandW - 5;
                if (verAvail >= 18) {
                    g.text(font, SkyHubTheme.truncate(font, ver, verAvail),
                        textStartX + brandW + 5, pillY + 6, SkyHubTheme.TEXT_MUTED, false);
                }
            }
        }

        // Header control: [20x20 Square Reload]
        boolean refreshHovered = mouseX >= btnRefreshX && mouseX <= btnRefreshX + btnRefreshSize
            && mouseY >= pillY && mouseY <= pillY + btnRefreshSize;
        SkyHubTheme.drawBox(
            g, btnRefreshX, pillY, btnRefreshSize, btnRefreshSize,
            refreshHovered ? SkyHubTheme.CARD_HOVER : SkyHubTheme.CARD_BG,
            refreshHovered ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_SUBTLE
        );
        SkyHubTheme.drawRefreshIcon(
            g,
            btnRefreshX + btnRefreshSize / 2,
            pillY + btnRefreshSize / 2,
            refreshHovered ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.TEXT_SECONDARY
        );

        // Sidebar
        renderSidebar(g, mouseX, mouseY);

        // Vertical divider
        g.verticalLine(contentX, bodyY, bodyY + bodyH, SkyHubTheme.BORDER_SUBTLE);

        // Main content area
        renderContentArea(g, mouseX, mouseY);

        // Footer bar
        renderFooter(g);

        // Tooltip for square reload button
        if (!modDropdownOpen && refreshHovered) {
            g.setTooltipForNextFrame(font, Component.literal("Reload mod registries"), mouseX, mouseY);
        }

        // Render vanilla EditBox widgets (searchBox & optional inlineStringBox)
        super.extractRenderState(g, mouseX, mouseY, partialTick);

        // Render brand/mod dropdown overlay on top of everything
        if (modDropdownOpen) {
            renderModDropdown(g, mouseX, mouseY);
        }
    }

    private static String skyHubVersionLabel() {
        String raw = FabricLoader.getInstance()
            .getModContainer(SkyHubClient.MOD_ID)
            .map(c -> c.getMetadata().getVersion().getFriendlyString())
            .orElse("");
        if (raw.isEmpty()) return "";
        int plus = raw.indexOf('+');
        String clean = plus > 0 ? raw.substring(0, plus) : raw;
        return clean.startsWith("v") ? clean : "v" + clean;
    }

    private int dropdownPopupW() {
        return Math.max(brandDropW, 196);
    }

    private int dropdownPopupH() {
        int total = 1 + visibleMods.size();
        int visible = Math.min(DROPDOWN_MAX_VISIBLE, total);
        return visible * DROPDOWN_ROW_H + 8;
    }

    private void renderModDropdown(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int dx = brandDropX;
        int dy = panelY + 11 + 20 + 2;
        int dw = dropdownPopupW();
        int dh = dropdownPopupH();

        int opaquePanelBg = 0xFF000000 | (SkyHubTheme.PANEL_BG & 0xFFFFFF);
        SkyHubTheme.drawBox(g, dx, dy, dw, dh, opaquePanelBg, SkyHubTheme.ACCENT_CYAN);
        g.enableScissor(dx + 1, dy + 1, dx + dw - 1, dy + dh - 1);

        int y = dy + 4 - (int) modDropdownScroll;
        int totalItems = 1 + visibleMods.size();
        SkyHubConfig cfg = SkyHubConfig.get();

        for (int i = 0; i < totalItems; i++) {
            boolean isSkyHub = (i == 0);
            ModEntry mod = isSkyHub ? null : visibleMods.get(i - 1);
            boolean isFavorite = mod != null && cfg.isModFavorite(mod.modId());
            boolean nextIsNonFavorite = isFavorite && i + 1 < totalItems
                && !cfg.isModFavorite(visibleMods.get(i).modId());

            if (y + DROPDOWN_ROW_H >= dy && y <= dy + dh) {
                boolean selected = isSkyHub ? !isScopedToMod() : mod.modId().equals(scopedModId);
                boolean hovered = mouseX >= dx + 2 && mouseX <= dx + dw - 2
                    && mouseY >= y && mouseY < y + DROPDOWN_ROW_H
                    && mouseY >= dy && mouseY <= dy + dh;

                int accent = isSkyHub ? SkyHubTheme.ACCENT_CYAN : mod.accentColor();
                if (selected || hovered) {
                    SkyHubTheme.drawBox(
                        g, dx + 3, y + 1, dw - 6, DROPDOWN_ROW_H - 2,
                        selected ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_HOVER,
                        selected ? accent : SkyHubTheme.BORDER_MUTED
                    );
                }

                g.fill(dx + 6, y + 4, dx + 9, y + DROPDOWN_ROW_H - 4, accent);

                String countText = isSkyHub
                    ? String.valueOf(scopedTotalSettings)
                    : (mod.settingCount() > 0 ? String.valueOf(mod.settingCount())
                        : (mod.hudWidgetCount() > 0 ? "HUD" : (mod.hasNativeMenu() ? "\u2197" : "\u2022")));
                int countW = font.width(countText);
                g.text(font, countText, dx + dw - 8 - countW, y + 6, SkyHubTheme.TEXT_MUTED, false);

                int labelX = dx + 14;
                if (isFavorite) {
                    String star = "\u2605";
                    g.text(font, star, labelX, y + 6, SkyHubTheme.ACCENT_AMBER, false);
                    labelX += font.width(star) + 3;
                }

                String label = isSkyHub ? "SKYHUB" : mod.displayName();
                int maxW = Math.max(24, dx + dw - 10 - countW - labelX);
                String drawnLabel = SkyHubTheme.truncate(font, label, maxW);
                g.text(
                    font,
                    drawnLabel,
                    labelX,
                    y + 6,
                    isSkyHub ? SkyHubTheme.ACCENT_CYAN : (selected ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_SECONDARY),
                    isSkyHub || selected
                );
                if (isSkyHub) {
                    String ver = skyHubVersionLabel();
                    if (!ver.isEmpty()) {
                        int labelW = font.width(drawnLabel);
                        int verAvail = maxW - labelW - 5;
                        if (verAvail >= 18) {
                            g.text(font, SkyHubTheme.truncate(font, ver, verAvail),
                                labelX + labelW + 5, y + 6, SkyHubTheme.TEXT_MUTED, false);
                        }
                    }
                }
            }

            if ((isSkyHub && totalItems > 1) || nextIsNonFavorite) {
                g.horizontalLine(dx + 6, dx + dw - 6, y + DROPDOWN_ROW_H - 1, SkyHubTheme.BORDER_MUTED);
            }
            y += DROPDOWN_ROW_H;
        }

        g.disableScissor();
    }

    private void renderSidebar(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        g.fill(panelX + 1, bodyY + 1, contentX, bodyY + bodyH, SkyHubTheme.SIDEBAR_BG);

        g.enableScissor(panelX + 1, sidebarListY, contentX, bodyY + bodyH);
        int y = sidebarListY + 5 - (int) sidebarScroll;

        if (isScopedToMod()) {
            renderScopedModCategorySidebarItems(g, y, mouseX, mouseY);
        } else {
            renderCustomSidebarItems(g, y, mouseX, mouseY);
        }

        g.disableScissor();
    }

    private void renderScopedModCategorySidebarItems(GuiGraphicsExtractor g, int startY, int mouseX, int mouseY) {
        int y = startY;
        boolean searching = isSearching();
        ModEntry mod = UnifiedRegistry.getInstance().mod(scopedModId);
        int accent = mod != null ? mod.accentColor() : SkyHubTheme.ACCENT_CYAN;

        for (int i = 0; i < visibleScopedCategories.size(); i++) {
            ModCategoryBucket bucket = visibleScopedCategories.get(i);
            if (y + SIDEBAR_ROW_H >= sidebarListY && y <= bodyY + bodyH) {
                boolean selected = !searching && bucket.name().equals(selectedScopedCategory);
                boolean hovered = isSidebarRowHovered(mouseX, mouseY, y);

                if (selected || hovered) {
                    SkyHubTheme.drawBox(
                        g, panelX + 5, y, SIDEBAR_W - 10, SIDEBAR_ROW_H - 2,
                        selected ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_HOVER,
                        selected ? accent : SkyHubTheme.BORDER_MUTED
                    );
                }
                if (selected) {
                    g.fill(panelX + 5, y + 2, panelX + 8, y + SIDEBAR_ROW_H - 4, accent);
                } else {
                    g.fill(panelX + 8, y + 5, panelX + 11, y + SIDEBAR_ROW_H - 7, accent);
                }

                String countText = String.valueOf(bucket.count());
                int countW = font.width(countText);
                g.text(font, countText, contentX - 10 - countW, y + 7, SkyHubTheme.TEXT_SECONDARY, false);

                int maxNameW = SIDEBAR_W - 30 - countW;
                String displayName = SkyHubTheme.truncate(font, bucket.name(), maxNameW);
                g.text(font, displayName, panelX + 16, y + 7,
                    selected ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_SECONDARY, false);
            }
            y += SIDEBAR_ROW_H;
            if (i == 0 && "All Settings".equals(bucket.name()) && visibleScopedCategories.size() > 1) {
                g.horizontalLine(panelX + 10, contentX - 10, y + 1, SkyHubTheme.BORDER_MUTED);
                y += 5;
            }
        }
    }

    private void renderCustomSidebarItems(GuiGraphicsExtractor g, int startY, int mouseX, int mouseY) {
        int y = startY;
        boolean searching = isSearching();

        for (int i = 0; i < customSections.size(); i++) {
            CustomMenuManager.EvaluatedSection sec = customSections.get(i);
            if (y + SIDEBAR_ROW_H >= sidebarListY && y <= bodyY + bodyH) {
                boolean selected = !searching && sec.id().equals(selectedCustomSectionId);
                boolean hovered = isSidebarRowHovered(mouseX, mouseY, y);

                if (selected || hovered) {
                    SkyHubTheme.drawBox(
                        g, panelX + 5, y, SIDEBAR_W - 10, SIDEBAR_ROW_H - 2,
                        selected ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_HOVER,
                        selected ? sec.accentColor() : SkyHubTheme.BORDER_MUTED
                    );
                }
                if (selected) {
                    g.fill(panelX + 5, y + 2, panelX + 8, y + SIDEBAR_ROW_H - 4, sec.accentColor());
                } else {
                    g.fill(panelX + 8, y + 5, panelX + 11, y + SIDEBAR_ROW_H - 7, sec.accentColor());
                }

                String countText = String.valueOf(sec.sidebarCount());
                int countW = font.width(countText);
                int countColor = sec.isWarnings() ? sec.accentColor() : SkyHubTheme.TEXT_SECONDARY;
                g.text(font, countText, contentX - 10 - countW, y + 7, countColor, sec.isWarnings());

                int maxNameW = SIDEBAR_W - 30 - countW;
                String displayName = SkyHubTheme.truncate(font, sec.title(), maxNameW);
                int titleColor = sec.isWarnings()
                    ? (selected ? SkyHubTheme.TEXT_PRIMARY : sec.accentColor())
                    : (selected ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_SECONDARY);
                g.text(font, displayName, panelX + 16, y + 7, titleColor, sec.isWarnings() && selected);
            }
            y += SIDEBAR_ROW_H;
            if (sec.dividerAfter() && i < customSections.size() - 1) {
                g.horizontalLine(panelX + 10, contentX - 10, y + 1, SkyHubTheme.BORDER_MUTED);
                y += 5;
            }
        }
    }

    private boolean isSidebarRowHovered(int mouseX, int mouseY, int y) {
        return mouseX >= panelX + 4 && mouseX < contentX - 4
            && mouseY >= y && mouseY < y + SIDEBAR_ROW_H - 2
            && mouseY >= sidebarListY && mouseY < bodyY + bodyH;
    }

    private ModEntry resolveActiveSingleMod() {
        return isScopedToMod() ? UnifiedRegistry.getInstance().mod(scopedModId) : null;
    }

    private void renderContentArea(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        ModEntry selectedMod = resolveActiveSingleMod();

        renderDetailBanner(g, selectedMod, mouseX, mouseY);

        listY = bodyY + DETAIL_BANNER_H;
        listH = bodyH - DETAIL_BANNER_H;

        if (visibleRows.isEmpty()) {
            renderEmptyOrFallbackState(g, selectedMod, mouseX, mouseY);
            return;
        }

        g.enableScissor(contentX + 1, listY, panelX + panelW - 1, listY + listH);

        SettingEntry hoveredForTooltip = null;
        SettingTreeBuilder.SectionNode hoveredHeaderForTooltip = null;
        SettingTreeBuilder.NoticeEntry hoveredNoticeForTooltip = null;
        int y = listY + 6 - (int) listScroll;
        int baseRowX = contentX + 10;
        int baseRowW = contentW - 24;

        for (SettingTreeBuilder.VisibleRow row : visibleRows) {
            if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr && hdr.depth() == 0 && y > listY + 6 - (int) listScroll) {
                y += 4;
            }
            int rowH = row.height();

            if (y + rowH >= listY && y <= listY + listH) {
                int indent = Math.min(row.depth(), 4) * 14;
                int rx = baseRowX + indent;
                int rw = Math.max(160, baseRowW - indent);

                // Subtle vertical tree guide lines for nested iPad hierarchy
                for (int d = 1; d <= Math.min(row.depth(), 4); d++) {
                    int gx = baseRowX + (d - 1) * 14 + 6;
                    g.verticalLine(gx, y, y + rowH, SkyHubTheme.BORDER_MUTED);
                }

                if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr) {
                    boolean hovered = mouseX >= rx && mouseX <= rx + rw
                        && mouseY >= y && mouseY < y + rowH - 2
                        && mouseY >= listY && mouseY < listY + listH;
                    renderSectionHeader(g, hdr, rx, y, rw, rowH - 2, hovered);
                    if (hovered && hdr.node().modulePath() != null && !hdr.node().modulePath().isBlank()) {
                        hoveredHeaderForTooltip = hdr.node();
                    }
                } else if (row instanceof SettingTreeBuilder.NoticeItemRow noticeRow) {
                    boolean hovered = mouseX >= rx && mouseX <= rx + rw
                        && mouseY >= y && mouseY < y + rowH
                        && mouseY >= listY && mouseY < listY + listH;
                    renderNoticeRow(g, noticeRow, rx, y, rw, rowH, hovered, mouseX, mouseY);
                    if (hovered) {
                        hoveredNoticeForTooltip = noticeRow.notice();
                    }
                } else if (row instanceof SettingTreeBuilder.SettingItemRow item) {
                    boolean hovered = mouseX >= rx && mouseX <= rx + rw
                        && mouseY >= y && mouseY < y + rowH
                        && mouseY >= listY && mouseY < listY + listH;
                    renderGroupedSettingRow(g, item, rx, y, rw, rowH, hovered, mouseX, mouseY);
                    if (hovered) {
                        hoveredForTooltip = item.entry();
                    }
                }
            }

            y += rowH;
            if (row instanceof SettingTreeBuilder.SettingItemRow item && item.lastInGroup()) {
                y += 4;
            } else if (row instanceof SettingTreeBuilder.NoticeItemRow noticeRow && noticeRow.lastInGroup()) {
                y += 4;
            }
        }

        g.disableScissor();

        // Scrollbar
        if (totalRowsHeight > listH) {
            int trackX = panelX + panelW - 7;
            int thumbH = Math.max(20, (int) ((double) listH * listH / totalRowsHeight));
            int maxScroll = Math.max(1, totalRowsHeight - listH);
            int thumbY = listY + 2 + (int) ((listScroll / maxScroll) * (listH - thumbH - 4));
            g.fill(trackX, listY + 2, trackX + 3, listY + listH - 2, SkyHubTheme.BORDER_MUTED);
            g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, SkyHubTheme.BORDER_SUBTLE);
        }

        if (hoveredHeaderForTooltip != null && editingStringEntry == null && !modDropdownOpen) {
            List<Component> lines = List.of(
                Component.literal(hoveredHeaderForTooltip.title()),
                Component.literal("Module path: " + hoveredHeaderForTooltip.modulePath()),
                Component.literal("Right-click header to copy path for custom menu JSON")
            );
            g.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY);
        } else if (hoveredNoticeForTooltip != null && editingStringEntry == null && !modDropdownOpen) {
            List<Component> lines = new ArrayList<>();
            lines.add(Component.literal(hoveredNoticeForTooltip.title()));
            if (hoveredNoticeForTooltip.detail() != null && !hoveredNoticeForTooltip.detail().isBlank()) {
                for (var seq : font.split(Component.literal(hoveredNoticeForTooltip.detail()), 260)) {
                    lines.add(Component.literal(extractSeq(seq)));
                }
            }
            g.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY);
        } else if (hoveredForTooltip != null && editingStringEntry == null && !modDropdownOpen) {
            List<Component> lines = new ArrayList<>();
            lines.add(Component.literal(hoveredForTooltip.name()));
            lines.add(Component.literal(hoveredForTooltip.modName() + " \u203A " + hoveredForTooltip.breadcrumb()));
            String copyHint = hoveredForTooltip.type() == dev.skyhub.model.SettingType.ENUM
                ? " (Right-click row to copy; right-click button cycles back)"
                : " (Right-click to copy)";
            lines.add(Component.literal("Path: " + hoveredForTooltip.modulePath() + copyHint));
            if (!hoveredForTooltip.description().isBlank()) {
                for (var seq : font.split(Component.literal(hoveredForTooltip.description()), 240)) {
                    lines.add(Component.literal(extractSeq(seq)));
                }
            }
            g.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY);
        }
    }

    private void renderDetailBanner(GuiGraphicsExtractor g, ModEntry selectedMod, int mouseX, int mouseY) {
        int bx = contentX + 1;
        int by = bodyY + 1;
        int bw = contentW - 2;
        g.fill(bx, by, bx + bw, by + DETAIL_BANNER_H - 1, SkyHubTheme.CARD_BG);
        g.horizontalLine(bx, bx + bw, by + DETAIL_BANNER_H - 1, SkyHubTheme.BORDER_SUBTLE);

        int accent;
        String title;
        String subtitle;

        if (isSearching()) {
            accent = selectedMod != null ? selectedMod.accentColor() : SkyHubTheme.ACCENT_CYAN;
            title = "Search: \"" + searchBox.getValue().trim() + "\"";
            subtitle = selectedMod != null
                ? filteredSettings.size() + " matches in " + selectedMod.displayName()
                : filteredSettings.size() + " matches across all categories";
        } else if (selectedMod != null) {
            accent = selectedMod.accentColor();
            title = selectedMod.displayName();
            subtitle = selectedMod.adapterName() + " \u00B7 " + selectedMod.settingCount() + " settings"
                + (selectedMod.hudWidgetCount() > 0 ? " \u00B7 " + selectedMod.hudWidgetCount() + " HUDs" : "");
        } else {
            CustomMenuManager.EvaluatedSection sec = findSelectedCustomSection();
            accent = sec != null ? sec.accentColor() : SkyHubTheme.ACCENT_CYAN;
            title = sec != null ? sec.title() : (activeCustomMenu != null ? activeCustomMenu.displayName() : "SkyHub");
            subtitle = (sec != null && !sec.subtitle().isBlank())
                ? sec.subtitle()
                : (filteredSettings.size() + " settings"
                    + (activeCustomMenu != null ? " \u00B7 " + activeCustomMenu.displayName() : ""));
        }

        g.fill(bx + 8, by + 7, bx + 11, by + DETAIL_BANNER_H - 8, accent);
        g.text(font, SkyHubTheme.truncate(font, title, Math.max(80, bw - 220)), bx + 17, by + 6, SkyHubTheme.TEXT_PRIMARY, true);
        g.text(font, SkyHubTheme.truncate(font, subtitle, Math.max(80, bw - 220)), bx + 17, by + 19, SkyHubTheme.TEXT_MUTED, false);

        // Right-side action pills in banner
        int right = bx + bw - 8;

        if (!isSearching() && hasCollapsibleSections()) {
            boolean allExpanded = areAllSectionsExpanded();
            String label = allExpanded ? "Collapse" : "Expand All";
            int w = 64;
            int x = right - w;
            boolean hov = mouseX >= x && mouseX <= x + w && mouseY >= by + 7 && mouseY <= by + 27;
            SkyHubTheme.drawPill(g, font, x, by + 7, w, 20, label,
                hov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                hov ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_SUBTLE,
                SkyHubTheme.TEXT_SECONDARY);
            right = x - 6;
        }

        if (selectedMod != null) {
            if (selectedMod.hasNativeMenu()) {
                int w = 88;
                int x = right - w;
                boolean hov = mouseX >= x && mouseX <= x + w && mouseY >= by + 7 && mouseY <= by + 27;
                SkyHubTheme.drawPill(g, font, x, by + 7, w, 20, "Native Menu \u2197",
                    hov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                    hov ? selectedMod.accentColor() : SkyHubTheme.BORDER_SUBTLE,
                    SkyHubTheme.TEXT_PRIMARY);
                right = x - 6;
            }
            if (selectedMod.hasNativeHud()) {
                int w = 80;
                int x = right - w;
                boolean hov = mouseX >= x && mouseX <= x + w && mouseY >= by + 7 && mouseY <= by + 27;
                SkyHubTheme.drawPill(g, font, x, by + 7, w, 20, "Native HUD \u2197",
                    hov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                    hov ? 0xFFA855F7 : SkyHubTheme.BORDER_SUBTLE,
                    SkyHubTheme.TEXT_SECONDARY);
            }
        }
    }

    private void renderSectionHeader(
        GuiGraphicsExtractor g,
        SettingTreeBuilder.SectionHeaderRow hdr,
        int x,
        int y,
        int w,
        int h,
        boolean hovered
    ) {
        SettingTreeBuilder.SectionNode node = hdr.node();
        boolean isRoot = hdr.depth() == 0;

        int bg = isRoot
            ? (hovered ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_HOVER)
            : (hovered ? SkyHubTheme.CARD_HOVER : SkyHubTheme.withAlpha(SkyHubTheme.CARD_BG, 0xCC));
        int border = hovered
            ? (node.modBadge() != null ? node.accentColor() : SkyHubTheme.ACCENT_CYAN)
            : (isRoot ? SkyHubTheme.BORDER_SUBTLE : SkyHubTheme.BORDER_MUTED);

        SkyHubTheme.drawBox(g, x, y, w, h, bg, border);
        if (isRoot && node.modBadge() != null) {
            g.fill(x + 1, y + 1, x + 4, y + h - 1, node.accentColor());
        }

        // Crisp pixel chevron
        int chevX = x + (isRoot ? 10 : 8);
        int chevY = y + (h - 6) / 2;
        SkyHubTheme.drawChevron(g, chevX, chevY, hdr.expanded(),
            hdr.expanded() ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.TEXT_SECONDARY);

        int textX = chevX + 11;
        if (node.modBadge() != null) {
            int bw = SkyHubTheme.drawBadge(g, font, textX, y + (h - 12) / 2, node.modBadge(), node.accentColor());
            textX += bw + 6;
        }

        String countLabel = String.valueOf(node.totalSettings());
        int countW = font.width(countLabel);
        int countPillW = countW + 10;
        int countPillX = x + w - countPillW - 6;
        SkyHubTheme.drawPill(g, font, countPillX, y + (h - 14) / 2, countPillW, 14, countLabel,
            SkyHubTheme.PANEL_BG, SkyHubTheme.BORDER_MUTED, SkyHubTheme.TEXT_MUTED);

        int maxTitleW = Math.max(40, countPillX - textX - 8);
        String renderedTitle = SkyHubTheme.truncate(font, node.title(), maxTitleW);
        int textY = y + (h - font.lineHeight) / 2 + 1;
        g.text(
            font,
            renderedTitle,
            textX,
            textY,
            isRoot ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_SECONDARY,
            isRoot
        );

        // In Warnings view, surface the canonical module path right on the header for easy copy-paste
        if (isViewingWarningsSection() && node.modulePath() != null && !node.modulePath().isBlank()) {
            int pathX = textX + font.width(renderedTitle) + 8;
            int availPathW = countPillX - pathX - 8;
            if (availPathW > 48) {
                g.text(
                    font,
                    SkyHubTheme.truncate(font, node.modulePath(), availPathW),
                    pathX,
                    textY,
                    SkyHubTheme.TEXT_MUTED,
                    false
                );
            }
        }
    }

    private void renderNoticeRow(
        GuiGraphicsExtractor g,
        SettingTreeBuilder.NoticeItemRow row,
        int x,
        int y,
        int w,
        int h,
        boolean hovered,
        int mouseX,
        int mouseY
    ) {
        SettingTreeBuilder.NoticeEntry notice = row.notice();
        g.fill(x, y, x + w, y + h, hovered ? SkyHubTheme.CARD_HOVER : SkyHubTheme.CARD_BG);
        g.verticalLine(x, y, y + h - 1, SkyHubTheme.BORDER_MUTED);
        g.verticalLine(x + w - 1, y, y + h - 1, SkyHubTheme.BORDER_MUTED);
        if (row.firstInGroup()) {
            g.horizontalLine(x, x + w - 1, y, SkyHubTheme.BORDER_MUTED);
        } else {
            g.horizontalLine(x + 10, x + w - 10, y, SkyHubTheme.BORDER_MUTED);
        }
        if (row.lastInGroup()) {
            g.horizontalLine(x, x + w - 1, y + h - 1, SkyHubTheme.BORDER_MUTED);
        }

        // Left warning accent stripe
        g.fill(x + 1, y + 2, x + 4, y + h - 2, notice.accentColor());

        int actionAreaW = (notice.actionLabel() != null && !notice.actionLabel().isBlank()) ? 98 : 8;
        int curX = x + 10;
        int titleX = curX;
        int titleY = (notice.detail() == null || notice.detail().isBlank()) ? (y + (h - font.lineHeight) / 2 + 1) : (y + 6);

        if (notice.badge() != null && !notice.badge().isBlank()) {
            int bw = SkyHubTheme.drawBadge(g, font, titleX, titleY - 2, notice.badge(), notice.accentColor());
            titleX += bw + 6;
        }

        int maxTitleW = Math.max(60, w - (titleX - x) - actionAreaW - 8);
        g.text(font, SkyHubTheme.truncate(font, notice.title(), maxTitleW), titleX, titleY, SkyHubTheme.TEXT_PRIMARY, false);

        if (notice.detail() != null && !notice.detail().isBlank()) {
            int maxDetailW = Math.max(60, w - (curX - x) - actionAreaW - 8);
            String cleanDetail = notice.detail().replaceAll("\\s*[\\r\\n]+\\s*", " ");
            g.text(font, SkyHubTheme.truncate(font, cleanDetail, maxDetailW), curX, y + 20, SkyHubTheme.TEXT_MUTED, false);
        }

        if (notice.actionLabel() != null && !notice.actionLabel().isBlank()) {
            int bw = Math.min(90, Math.max(50, font.width(notice.actionLabel()) + 14));
            int bx = x + w - 8 - bw;
            int by = y + (h - 20) / 2;
            boolean btnHov = mouseX >= bx && mouseX <= bx + bw && mouseY >= by && mouseY <= by + 20;
            SkyHubTheme.drawPill(
                g, font, bx, by, bw, 20, notice.actionLabel(),
                btnHov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                btnHov ? notice.accentColor() : SkyHubTheme.BORDER_SUBTLE,
                btnHov ? SkyHubTheme.TEXT_PRIMARY : notice.accentColor()
            );
        }
    }

    private void renderGroupedSettingRow(
        GuiGraphicsExtractor g,
        SettingTreeBuilder.SettingItemRow item,
        int x,
        int y,
        int w,
        int h,
        boolean hovered,
        int mouseX,
        int mouseY
    ) {
        SettingEntry entry = item.entry();

        // iPad grouped inset card background
        g.fill(x, y, x + w, y + h, hovered ? SkyHubTheme.CARD_HOVER : SkyHubTheme.CARD_BG);
        g.verticalLine(x, y, y + h - 1, SkyHubTheme.BORDER_MUTED);
        g.verticalLine(x + w - 1, y, y + h - 1, SkyHubTheme.BORDER_MUTED);
        if (item.firstInGroup()) {
            g.horizontalLine(x, x + w - 1, y, SkyHubTheme.BORDER_MUTED);
        } else {
            // Subtle iPad inset separator line between rows in the same section
            g.horizontalLine(x + 10, x + w - 10, y, SkyHubTheme.BORDER_MUTED);
        }
        if (item.lastInGroup()) {
            g.horizontalLine(x, x + w - 1, y + h - 1, SkyHubTheme.BORDER_MUTED);
        }

        int curX = x + 10;
        int controlAreaW = 148;
        int titleX = curX;
        int titleY = entry.description().isBlank() ? (y + (h - font.lineHeight) / 2 + 1) : (y + 6);

        // Show compact colored mod badge when viewing cross-mod feature groups
        if (resolveActiveSingleMod() == null) {
            String badge = ModCatalog.shortLabel(entry.modId(), entry.modName());
            int bw = SkyHubTheme.drawBadge(g, font, titleX, titleY - 2, badge, entry.modAccentColor());
            titleX += bw + 5;
        }

        int leftTextMaxW = Math.max(80, w - (titleX - x) - controlAreaW - 12);

        // Title line
        String title = SkyHubTheme.truncate(font, item.displayTitle(), leftTextMaxW);
        g.text(font, title, titleX, titleY, SkyHubTheme.TEXT_PRIMARY, false);

        // Description line (if present; flatten newlines so they don't render as missing-glyph boxes)
        if (!entry.description().isBlank()) {
            int descMaxW = Math.max(80, w - (curX - x) - controlAreaW - 12);
            String singleLineDesc = entry.description().replaceAll("\\s*[\\r\\n]+\\s*", " ");
            g.text(
                font,
                SkyHubTheme.truncate(font, singleLineDesc, descMaxW),
                curX,
                y + 20,
                SkyHubTheme.TEXT_MUTED,
                false
            );
        }

        // Control area on right
        int ctrlRight = x + w - 8;
        int ctrlY = y + (h - 20) / 2;

        if (entry.isModified()) {
            int resetX = ctrlRight - 18;
            boolean rHov = mouseX >= resetX && mouseX <= resetX + 18 && mouseY >= ctrlY && mouseY <= ctrlY + 20;
            SkyHubTheme.drawPill(g, font, resetX, ctrlY, 18, 20, "\u21BA",
                rHov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                rHov ? SkyHubTheme.ACCENT_AMBER : SkyHubTheme.BORDER_SUBTLE,
                rHov ? SkyHubTheme.ACCENT_AMBER : SkyHubTheme.TEXT_MUTED);
            ctrlRight = resetX - 5;
        }

        switch (entry.type()) {
            case BOOLEAN -> {
                boolean on = entry.getBooleanValue();
                int bw = 54;
                int bx = ctrlRight - bw;
                SkyHubTheme.drawPill(
                    g, font, bx, ctrlY, bw, 20,
                    on ? "ON" : "OFF",
                    on ? SkyHubTheme.ACCENT_GREEN_BG : SkyHubTheme.PANEL_BG,
                    on ? SkyHubTheme.ACCENT_GREEN : SkyHubTheme.BORDER_SUBTLE,
                    on ? SkyHubTheme.ACCENT_GREEN : SkyHubTheme.TEXT_MUTED
                );
            }
            case ENUM -> {
                int bw = 116;
                int bx = ctrlRight - bw;
                String val = SkyHubTheme.truncate(font, "\u25C2 " + entry.formattedValue() + " \u25B8", bw - 8);
                SkyHubTheme.drawPill(g, font, bx, ctrlY, bw, 20, val,
                    SkyHubTheme.PANEL_BG, SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.ACCENT_CYAN);
            }
            case INT, FLOAT, DOUBLE -> {
                int minusW = 16;
                int plusW = 16;
                int sliderW = 84;
                int plusX = ctrlRight - plusW;
                int sliderX = plusX - 3 - sliderW;
                int minusX = sliderX - 3 - minusW;

                SkyHubTheme.drawPill(g, font, minusX, ctrlY, minusW, 20, "-",
                    SkyHubTheme.PANEL_BG, SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.TEXT_SECONDARY);
                SkyHubTheme.drawPill(g, font, plusX, ctrlY, plusW, 20, "+",
                    SkyHubTheme.PANEL_BG, SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.TEXT_SECONDARY);

                SkyHubTheme.drawBox(g, sliderX, ctrlY, sliderW, 20, SkyHubTheme.INPUT_BG, SkyHubTheme.BORDER_SUBTLE);
                double ratio = entry.max() > entry.min()
                    ? Math.max(0.0, Math.min(1.0, (entry.getDoubleValue() - entry.min()) / (entry.max() - entry.min())))
                    : 0.0;
                int fillW = (int) Math.round((sliderW - 2) * ratio);
                if (fillW > 0) {
                    g.fill(sliderX + 1, ctrlY + 1, sliderX + 1 + fillW, ctrlY + 19,
                        SkyHubTheme.withAlpha(entry.modAccentColor(), 0x66));
                }
                g.centeredText(font, entry.formattedValue(), sliderX + sliderW / 2, ctrlY + 6, SkyHubTheme.TEXT_PRIMARY);
            }
            case STRING -> {
                int bw = 120;
                int bx = ctrlRight - bw;
                if (editingStringEntry == entry && inlineStringBox != null) {
                    inlineStringBox.setX(bx);
                    inlineStringBox.setY(ctrlY + 1);
                    inlineStringBox.setWidth(bw);
                } else {
                    String preview = entry.getStringValue();
                    if (preview.isEmpty()) preview = "(empty)";
                    SkyHubTheme.drawPill(g, font, bx, ctrlY, bw, 20,
                        SkyHubTheme.truncate(font, preview, bw - 10),
                        SkyHubTheme.INPUT_BG, SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.TEXT_SECONDARY);
                }
            }
            case COLOR -> {
                int bw = 78;
                int bx = ctrlRight - bw;
                int argb = entry.getColorValue();
                SkyHubTheme.drawBox(g, bx, ctrlY, bw, 20, SkyHubTheme.PANEL_BG, SkyHubTheme.BORDER_SUBTLE);
                g.fill(bx + 4, ctrlY + 4, bx + 16, ctrlY + 16, 0xFF000000 | (argb & 0xFFFFFF));
                g.outline(bx + 4, ctrlY + 4, 12, 12, SkyHubTheme.BORDER_SUBTLE);
                g.text(font, entry.formattedValue(), bx + 20, ctrlY + 6, SkyHubTheme.TEXT_SECONDARY, false);
            }
            case ACTION -> {
                int bw = 64;
                int bx = ctrlRight - bw;
                SkyHubTheme.drawPill(g, font, bx, ctrlY, bw, 20, "Run",
                    SkyHubTheme.PANEL_BG, SkyHubTheme.ACCENT_CYAN, SkyHubTheme.ACCENT_CYAN);
            }
        }
    }

    private void renderEmptyOrFallbackState(GuiGraphicsExtractor g, ModEntry selectedMod, int mouseX, int mouseY) {
        int cx = contentX + contentW / 2;
        int cy = listY + listH / 2 - 26;

        if (selectedMod != null && selectedMod.settingCount() == 0) {
            int cardW = Math.min(340, contentW - 40);
            int cardH = 96;
            int cardX = cx - cardW / 2;
            SkyHubTheme.drawBox(g, cardX, cy, cardW, cardH, SkyHubTheme.CARD_BG, SkyHubTheme.BORDER_SUBTLE);
            g.centeredText(font, selectedMod.displayName() + " (Fallback Mode)", cx, cy + 14, SkyHubTheme.TEXT_PRIMARY);
            String detail = SkyHubTheme.truncate(font, selectedMod.statusDetail(), cardW - 24);
            g.centeredText(font, detail, cx, cy + 30, SkyHubTheme.TEXT_SECONDARY);

            if (selectedMod.hasNativeMenu()) {
                int bw = 160;
                int bx = cx - bw / 2;
                int by = cy + 54;
                boolean hov = mouseX >= bx && mouseX <= bx + bw && mouseY >= by && mouseY <= by + 24;
                SkyHubTheme.drawPill(g, font, bx, by, bw, 24, "Open Native Menu \u2197",
                    hov ? SkyHubTheme.withAlpha(selectedMod.accentColor(), 0x55) : SkyHubTheme.withAlpha(selectedMod.accentColor(), 0x33),
                    selectedMod.accentColor(),
                    SkyHubTheme.TEXT_PRIMARY);
            }
        } else {
            g.centeredText(font, "No settings matched.", cx, cy + 16, SkyHubTheme.TEXT_SECONDARY);
            g.centeredText(font, "Try another search query or switch sections.", cx, cy + 32, SkyHubTheme.TEXT_MUTED);
        }
    }

    private void renderFooter(GuiGraphicsExtractor g) {
        int fy = panelY + panelH - FOOTER_H;
        g.fill(panelX + 1, fy, panelX + panelW - 1, panelY + panelH - 1, SkyHubTheme.SIDEBAR_BG);
        g.horizontalLine(panelX, panelX + panelW - 1, fy, SkyHubTheme.BORDER_SUBTLE);

        UnifiedRegistry reg = UnifiedRegistry.getInstance();
        SkyHubConfig cfg = SkyHubConfig.get();
        long enabledHuds = reg.hudWidgets().stream().filter(w -> cfg.isModEnabled(w.modId())).count();
        String left = filteredSettings.size() + " settings  \u00B7  " + scopedTotalSettings + " total  \u00B7  "
            + enabledHuds + " HUDs";
        g.text(font, left, panelX + 10, fy + 7, SkyHubTheme.TEXT_MUTED, false);

        if (System.currentTimeMillis() < toastExpiresAt && !toastMessage.isBlank()) {
            g.centeredText(font, toastMessage, panelX + panelW / 2, fy + 7, SkyHubTheme.ACCENT_GREEN);
        }

        String hints = "Tab: HUD Canvas  \u00B7  Esc: Close";
        g.text(font, hints, panelX + panelW - 10 - font.width(hints), fy + 7, SkyHubTheme.TEXT_MUTED, false);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
        double mx = event.x();
        double my = event.y();
        int button = event.button();

        // 0. Open brand/mod dropdown intercepts clicks first
        if (modDropdownOpen) {
            int dx = brandDropX;
            int dy = panelY + 11 + 20 + 2;
            int dw = dropdownPopupW();
            int dh = dropdownPopupH();
            if (mx >= dx && mx <= dx + dw && my >= dy && my <= dy + dh) {
                int y = dy + 4 - (int) modDropdownScroll;
                int totalItems = 1 + visibleMods.size();
                for (int i = 0; i < totalItems; i++) {
                    if (my >= y && my < y + DROPDOWN_ROW_H) {
                        closeInlineStringEditor(true);
                        if (i == 0) {
                            scopedModId = null;
                        } else {
                            scopedModId = visibleMods.get(i - 1).modId();
                            selectedScopedCategory = null;
                        }
                        modDropdownOpen = false;
                        sidebarScroll = 0;
                        listScroll = 0;
                        rebuildFilteredViews(true);
                        return true;
                    }
                    y += DROPDOWN_ROW_H;
                }
                modDropdownOpen = false;
                return true;
            }
            modDropdownOpen = false;
            // If clicking the dropdown trigger button itself, consume so it doesn't immediately reopen
            if (mx >= brandDropX && mx <= brandDropX + brandDropW && my >= panelY + 11 && my <= panelY + 31) {
                return true;
            }
        }

        // 1. Header brand dropdown & reload button
        int pillY = panelY + 11;
        if (my >= pillY && my <= pillY + 20) {
            if (mx >= brandDropX && mx <= brandDropX + brandDropW) {
                closeInlineStringEditor(true);
                modDropdownOpen = true;
                modDropdownScroll = 0;
                return true;
            }
            if (mx >= btnRefreshX && mx <= btnRefreshX + btnRefreshSize) {
                closeInlineStringEditor(true);
                CustomMenuManager.getInstance().reload();
                UnifiedRegistry.getInstance().refresh();
                rebuildFilteredViews(false);
                showToast("Reloaded registries & custom menus");
                return true;
            }
        }

        // 2. Sidebar list click
        if (mx >= panelX + 4 && mx < contentX - 4 && my >= sidebarListY && my < bodyY + bodyH) {
            closeInlineStringEditor(true);
            int y = sidebarListY + 5 - (int) sidebarScroll;
            if (isScopedToMod()) {
                for (int i = 0; i < visibleScopedCategories.size(); i++) {
                    ModCategoryBucket bucket = visibleScopedCategories.get(i);
                    if (my >= y && my < y + SIDEBAR_ROW_H - 2) {
                        selectedScopedCategory = bucket.name();
                        if (isSearching()) {
                            searchBox.setValue("");
                        }
                        listScroll = 0;
                        rebuildFilteredViews(true);
                        return true;
                    }
                    y += SIDEBAR_ROW_H;
                    if (i == 0 && "All Settings".equals(bucket.name()) && visibleScopedCategories.size() > 1) {
                        y += 5;
                    }
                }
            } else {
                for (int i = 0; i < customSections.size(); i++) {
                    CustomMenuManager.EvaluatedSection sec = customSections.get(i);
                    if (my >= y && my < y + SIDEBAR_ROW_H - 2) {
                        selectedCustomSectionId = sec.id();
                        if (isSearching()) {
                            searchBox.setValue("");
                        }
                        listScroll = 0;
                        rebuildFilteredViews(true);
                        return true;
                    }
                    y += SIDEBAR_ROW_H;
                    if (sec.dividerAfter() && i < customSections.size() - 1) {
                        y += 5;
                    }
                }
            }
        }

        // 4. Detail banner buttons (Expand/Collapse + Native Menu/HUD)
        ModEntry selectedMod = resolveActiveSingleMod();
        if (my >= bodyY + 7 && my <= bodyY + 27 && mx >= contentX) {
            int right = contentX + contentW - 9;
            if (!isSearching() && hasCollapsibleSections()) {
                int w = 64;
                int x = right - w;
                if (mx >= x && mx <= x + w) {
                    if (areAllSectionsExpanded()) {
                        collapseAllSections();
                    } else {
                        expandAllSections();
                    }
                    return true;
                }
                right = x - 6;
            }
            if (selectedMod != null) {
                if (selectedMod.hasNativeMenu()) {
                    int w = 88;
                    int x = right - w;
                    if (mx >= x && mx <= x + w) {
                        closeInlineStringEditor(true);
                        if (!NativeMenuLauncher.openNativeConfig(selectedMod, this)) {
                            showToast("Could not open native menu for " + selectedMod.displayName());
                        }
                        return true;
                    }
                    right = x - 6;
                }
                if (selectedMod.hasNativeHud()) {
                    int w = 80;
                    int x = right - w;
                    if (mx >= x && mx <= x + w) {
                        closeInlineStringEditor(true);
                        if (!NativeMenuLauncher.openNativeHud(selectedMod)) {
                            showToast("Native HUD requires being in-world");
                        }
                        return true;
                    }
                }
            }
        }

        // 5. Fallback big button when selected mod has 0 settings
        if (selectedMod != null && visibleRows.isEmpty() && selectedMod.hasNativeMenu()) {
            int cx = contentX + contentW / 2;
            int cy = listY + listH / 2 - 26;
            int bw = 160;
            int bx = cx - bw / 2;
            int by = cy + 54;
            if (mx >= bx && mx <= bx + bw && my >= by && my <= by + 24) {
                if (!NativeMenuLauncher.openNativeConfig(selectedMod, this)) {
                    showToast("Native menu requires being in-world");
                }
                return true;
            }
        }

        // Let active EditBox handle clicks inside itself first
        if (super.mouseClicked(event, isDoubleClick)) {
            return true;
        }

        // 6. Collapsible section headers & setting rows click
        if (mx >= contentX && mx < panelX + panelW && my >= listY && my < listY + listH) {
            int baseRowX = contentX + 10;
            int baseRowW = contentW - 24;
            int y = listY + 6 - (int) listScroll;

            for (SettingTreeBuilder.VisibleRow row : visibleRows) {
                if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr && hdr.depth() == 0 && y > listY + 6 - (int) listScroll) {
                    y += 4;
                }
                int rowH = row.height();
                int indent = Math.min(row.depth(), 4) * 14;
                int rx = baseRowX + indent;
                int rw = Math.max(160, baseRowW - indent);

                if (my >= y && my < y + rowH && mx >= rx && mx <= rx + rw) {
                    if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr) {
                        closeInlineStringEditor(true);
                        if (button == 1 && hdr.node().modulePath() != null && !hdr.node().modulePath().isBlank()) {
                            copyToClipboard(hdr.node().modulePath());
                            return true;
                        }
                        if (!isSearching()) {
                            String key = hdr.node().key();
                            if (!expandedSections.remove(key)) {
                                expandedSections.add(key);
                            }
                            rebuildVisibleRows();
                        }
                        return true;
                    } else if (row instanceof SettingTreeBuilder.NoticeItemRow noticeRow) {
                        closeInlineStringEditor(true);
                        return handleNoticeRowClick(noticeRow.notice(), rx, y, rw, rowH, mx, my, button);
                    } else if (row instanceof SettingTreeBuilder.SettingItemRow item) {
                        if (handleSettingRowClick(item.entry(), rx, y, rw, rowH, mx, my, button)) {
                            return true;
                        }
                        if (button == 1) {
                            copyToClipboard(item.entry().modulePath());
                            return true;
                        }
                        return false;
                    }
                }

                y += rowH;
                if (row instanceof SettingTreeBuilder.SettingItemRow item && item.lastInGroup()) {
                    y += 4;
                } else if (row instanceof SettingTreeBuilder.NoticeItemRow noticeRow && noticeRow.lastInGroup()) {
                    y += 4;
                }
            }
        }

        closeInlineStringEditor(true);
        return false;
    }

    private void copyToClipboard(String text) {
        if (text == null || text.isBlank()) return;
        if (minecraft != null && minecraft.keyboardHandler != null) {
            minecraft.keyboardHandler.setClipboard(text);
        }
        showToast("Copied \"" + text + "\"");
    }

    private boolean handleNoticeRowClick(
        SettingTreeBuilder.NoticeEntry notice,
        int rowX,
        int rowY,
        int rowW,
        int rowH,
        double mx,
        double my,
        int button
    ) {
        if (button == 1 && notice.copyValue() != null && !notice.copyValue().isBlank()) {
            copyToClipboard(notice.copyValue());
            return true;
        }
        if (notice.actionLabel() == null || notice.actionLabel().isBlank()) {
            return false;
        }
        int bw = Math.min(90, Math.max(50, font.width(notice.actionLabel()) + 14));
        int bx = rowX + rowW - 8 - bw;
        int by = rowY + (rowH - 20) / 2;
        if (mx < bx || mx > bx + bw || my < by || my > by + 20) {
            return false;
        }
        if (notice.targetModId() != null) {
            ModEntry mod = UnifiedRegistry.getInstance().mod(notice.targetModId());
            if (mod != null && NativeMenuLauncher.openNativeConfig(mod, this)) {
                return true;
            }
            showToast("Could not open native menu for " + notice.targetModId());
            return true;
        }
        if (notice.copyValue() != null) {
            copyToClipboard(notice.copyValue());
            return true;
        }
        return false;
    }

    private boolean handleSettingRowClick(
        SettingEntry entry,
        int rowX,
        int rowY,
        int rowW,
        int rowH,
        double mx,
        double my,
        int button
    ) {
        int ctrlRight = rowX + rowW - 8;
        int ctrlY = rowY + (rowH - 20) / 2;

        if (entry.isModified()) {
            int resetX = ctrlRight - 18;
            if (button == 0 && mx >= resetX && mx <= resetX + 18 && my >= ctrlY && my <= ctrlY + 20) {
                closeInlineStringEditor(false);
                if (entry.reset()) {
                    showToast("Reset " + entry.name() + " (" + entry.modName() + ")");
                }
                return true;
            }
            ctrlRight = resetX - 5;
        }

        boolean inCtrlY = my >= ctrlY && my <= ctrlY + 20;

        // Right-click only interacts with the ENUM cycle button (to step backward);
        // anywhere else on a setting row falls through to copy the module path.
        if (button != 0 && entry.type() != dev.skyhub.model.SettingType.ENUM) {
            return false;
        }

        switch (entry.type()) {
            case BOOLEAN -> {
                int bw = 54;
                int bx = ctrlRight - bw;
                if (!inCtrlY || mx < bx || mx > bx + bw) {
                    closeInlineStringEditor(true);
                    return false;
                }
                closeInlineStringEditor(true);
                if (entry.toggle()) {
                    showToast(entry.name() + ": " + entry.formattedValue() + " \u00B7 Saved to " + entry.modName());
                }
                return true;
            }
            case ENUM -> {
                int bw = 116;
                int bx = ctrlRight - bw;
                if (!inCtrlY || mx < bx || mx > bx + bw) {
                    closeInlineStringEditor(true);
                    return false;
                }
                closeInlineStringEditor(true);
                int delta = (button == 1) ? -1 : 1;
                if (entry.cycleEnum(delta)) {
                    showToast(entry.name() + ": " + entry.formattedValue() + " \u00B7 Saved to " + entry.modName());
                }
                return true;
            }
            case INT, FLOAT, DOUBLE -> {
                closeInlineStringEditor(true);
                if (!inCtrlY) return false;
                int plusX = ctrlRight - 16;
                int sliderX = plusX - 3 - 84;
                int minusX = sliderX - 3 - 16;

                if (mx >= minusX && mx <= minusX + 16) {
                    if (entry.stepNumeric(-1)) {
                        showToast(entry.name() + ": " + entry.formattedValue() + " \u00B7 Saved to " + entry.modName());
                    }
                    return true;
                }
                if (mx >= plusX && mx <= plusX + 16) {
                    if (entry.stepNumeric(1)) {
                        showToast(entry.name() + ": " + entry.formattedValue() + " \u00B7 Saved to " + entry.modName());
                    }
                    return true;
                }
                if (mx >= sliderX && mx <= sliderX + 84) {
                    draggingSliderEntry = entry;
                    draggingSliderX = sliderX;
                    draggingSliderW = 84;
                    updateDraggedSlider(mx);
                    return true;
                }
                return false;
            }
            case STRING -> {
                int bw = 120;
                int bx = ctrlRight - bw;
                if (!inCtrlY || mx < bx || mx > bx + bw) {
                    closeInlineStringEditor(true);
                    return false;
                }
                openInlineStringEditor(entry, bx, ctrlY + 1, bw);
                return true;
            }
            case ACTION -> {
                int bw = 64;
                int bx = ctrlRight - bw;
                if (!inCtrlY || mx < bx || mx > bx + bw) {
                    closeInlineStringEditor(true);
                    return false;
                }
                closeInlineStringEditor(true);
                entry.triggerAction();
                showToast("Triggered " + entry.name());
                return true;
            }
            default -> {
                closeInlineStringEditor(true);
                return false;
            }
        }
    }

    private void updateDraggedSlider(double mx) {
        if (draggingSliderEntry == null) return;
        double ratio = Math.max(0.0, Math.min(1.0, (mx - draggingSliderX) / draggingSliderW));
        double raw = draggingSliderEntry.min() + ratio * (draggingSliderEntry.max() - draggingSliderEntry.min());
        if (draggingSliderEntry.step() > 0) {
            raw = Math.round(raw / draggingSliderEntry.step()) * draggingSliderEntry.step();
        }
        if (draggingSliderEntry.setNumeric(raw)) {
            showToast(draggingSliderEntry.name() + ": " + draggingSliderEntry.formattedValue()
                + " \u00B7 Saved to " + draggingSliderEntry.modName());
        }
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (draggingSliderEntry != null) {
            updateDraggedSlider(event.x());
            return true;
        }
        return super.mouseDragged(event, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingSliderEntry != null) {
            draggingSliderEntry = null;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (modDropdownOpen) {
            int dx = brandDropX;
            int dy = panelY + 11 + 20 + 2;
            int dw = dropdownPopupW();
            int dh = dropdownPopupH();
            if (mouseX >= dx && mouseX <= dx + dw && mouseY >= dy && mouseY <= dy + dh) {
                modDropdownScroll -= scrollY * 20.0;
                clampScrolls();
                return true;
            }
        }
        if (mouseX >= panelX && mouseX < contentX && mouseY >= sidebarListY && mouseY < bodyY + bodyH) {
            sidebarScroll -= scrollY * 22.0;
            clampScrolls();
            return true;
        }
        if (mouseX >= contentX && mouseX < panelX + panelW && mouseY >= listY && mouseY < listY + listH) {
            listScroll -= scrollY * 32.0;
            clampScrolls();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (modDropdownOpen && key == GLFW.GLFW_KEY_ESCAPE) {
            modDropdownOpen = false;
            return true;
        }
        if (inlineStringBox != null && inlineStringBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                closeInlineStringEditor(true);
                return true;
            }
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                closeInlineStringEditor(false);
                return true;
            }
            return super.keyPressed(event);
        }

        if (key == GLFW.GLFW_KEY_TAB) {
            minecraft.gui.setScreen(new UnifiedHudCanvasScreen(this));
            return true;
        }
        if (key == GLFW.GLFW_KEY_F && (event.modifiers() & GLFW.GLFW_MOD_CONTROL) != 0) {
            setFocused(searchBox);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (inlineStringBox != null && inlineStringBox.isFocused()) {
            return super.charTyped(event);
        }
        if (searchBox != null && !searchBox.isFocused()) {
            setFocused(searchBox);
        }
        return super.charTyped(event);
    }

    @Override
    public void onClose() {
        closeInlineStringEditor(true);
        minecraft.gui.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static String extractSeq(net.minecraft.util.FormattedCharSequence seq) {
        StringBuilder sb = new StringBuilder();
        seq.accept((idx, style, codePoint) -> {
            sb.appendCodePoint(codePoint);
            return true;
        });
        return sb.toString();
    }
}
