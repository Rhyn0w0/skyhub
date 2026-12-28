package dev.skyhub.ui;

import dev.skyhub.SkyHubClient;
import dev.skyhub.config.CustomMenuManager;
import dev.skyhub.config.SkyHubConfig;
import dev.skyhub.model.ModCatalog;
import dev.skyhub.registry.FuzzySearchIndex;
import dev.skyhub.registry.HudSearchIndex;
import dev.skyhub.registry.SearchQuery;
import dev.skyhub.registry.SkyHubRegistry;
import dev.uniconfig.api.ConfigModule;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.UnifiedRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class SkyHubScreen extends Screen {
    private static final int MARGIN = 14;
    private static final int HEADER_H = 34;
    private static final int FOOTER_H = 26;
    private int sidebarWidth, sidebarHeight;
    private static final int SIDEBAR_ROW_H = 21;
    private static final int DETAIL_BANNER_H = 34;
    private static final int DROPDOWN_ROW_H = 20;
    private static final int DROPDOWN_MAX_VISIBLE = 12;

    private final Screen parent;
    private final String versionLabel = skyHubVersionLabel();
    private EditBox searchBox;
    private Pattern searchHighlight;
    private int selectedResult;
    private List<HudWidget> matchedHuds = List.of();
    private SettingEntry locatedEntry;
    private String locatedModuleId;
    private ConfigModule pendingFocusModule;
    private Object tooltipTarget;
    private String customTooltipText;
    private long tooltipSince;

    // Inline string editor state
    private SettingEntry editingStringEntry;
    private EditBox inlineStringBox;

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

    public static SkyHubScreen forModule(Screen parent, ConfigModule module) {
        SkyHubScreen screen = new SkyHubScreen(parent);
        screen.pendingFocusModule = module;
        return screen;
    }

    public void focusModule(ConfigModule module) {
        if (module == null) return;
        if (searchBox == null) {
            this.pendingFocusModule = module;
            return;
        }
        applyFocusModule(module);
    }

    @Override
    protected void init() {
        SkyHubRegistry.INSTANCE.ensureInitialized();
        computeLayout();

        String prevQuery = searchBox != null ? searchBox.getValue() : "";
        int searchX = brandDropX + brandDropW + 16;
        int searchW = btnRefreshX - searchX - 8;
        int searchY = panelY + 7;

        searchBox = new EditBox(font, searchX, searchY, searchW, 20, Component.translatable("skyhub.search.placeholder"));
        searchBox.setMaxLength(120);
        searchBox.setValue(prevQuery);
        searchBox.setHint(Component.translatable("skyhub.search.placeholder").withColor(SkyHubTheme.TEXT_MUTED & 0xFFFFFF));
        searchBox.setResponder(q -> {
            listScroll = 0;
            if (isSearching()) {
                searchSettings(q);
                rebuildVisibleRows();
            } else {
                rebuildFilteredViews(false);
            }
        });
        addRenderableWidget(searchBox);

        int previousSelection = selectedResult;
        rebuildFilteredViews(prevQuery.isEmpty() && sectionRoots.isEmpty());
        if (pendingFocusModule != null) {
            ConfigModule target = pendingFocusModule;
            pendingFocusModule = null;
            applyFocusModule(target);
        } else if (isSearching()) {
            setFocused(searchBox);
            selectedResult = Math.clamp(previousSelection, 0, Math.max(0, visibleRows.size() - 1));
            if (!visibleRows.isEmpty()) revealSelectedResult();
        }
    }

    private void computeLayout() {
        panelX = width < 520 ? 5 : MARGIN;
        panelY = height < 330 ? 5 : MARGIN;
        panelW = width - panelX * 2;
        panelH = height - panelY * 2;
        sidebarWidth = Math.clamp(panelW / 3, 96, 164);

        bodyY = panelY + HEADER_H;
        bodyH = panelH - HEADER_H - FOOTER_H;
        sidebarListY = bodyY + 1;
        sidebarListH = Math.max(40, bodyH - 1);
        contentX = panelX + sidebarWidth;
        contentW = panelW - sidebarWidth;

        // Left-aligned header brand/mod dropdown
        brandDropX = panelX + 8;
        int brandWidth = 45 + font.width("SkyHub") + font.width(versionLabel);
        brandDropW = Math.max(sidebarWidth - 16, Math.min(brandWidth, panelW - 150));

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

    private void searchSettings(String query) {
        String terms = Pattern.compile("[\\s_./›>:@-]+").splitAsStream(SearchQuery.parse(query).text())
            .filter(term -> !term.isBlank()).distinct()
            .sorted(Comparator.comparingInt(String::length).reversed())
            .map(Pattern::quote).collect(Collectors.joining("|"));
        searchHighlight = terms.isEmpty() ? null : Pattern.compile(terms, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        SkyHubConfig cfg = SkyHubConfig.get();
        selectedResult = 0;
        locatedEntry = null;
        var options = new FuzzySearchIndex.FilterOptions(query.trim(), scopedModId, cfg::isModEnabled, cfg.favoriteMods());
        matchedHuds = SkyHubRegistry.hudIndex().search(options, HudSearchIndex.Surface.HUB);
        filteredSettings = SkyHubRegistry.settingsIndex().search(options);
        if (!hiddenSettingIds.isEmpty()) {
            filteredSettings = filteredSettings.stream().filter(s -> !hiddenSettingIds.contains(s.id())).toList();
        }
    }

    private void rebuildFilteredViews(boolean resetExpansion) {
        UnifiedRegistry reg = SkyHubRegistry.INSTANCE;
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
            .thenComparingInt(m -> ModCatalog.sortPriority(m.modId()))
            .thenComparing(ModEntry::displayName, String.CASE_INSENSITIVE_ORDER));
        visibleMods = modsOut;

        if (scopedModId != null && visibleMods.stream().noneMatch(m -> m.modId().equals(scopedModId))) {
            scopedModId = null;
        }

        // Collect all enabled-mod settings & HUD widgets once
        List<SettingEntry> scopedSettings = new ArrayList<>();
        for (SettingEntry s : reg.settings()) {
            if (!cfg.isModEnabled(s.modId())) continue;
            scopedSettings.add(s);
        }
        List<HudWidget> scopedHuds = new ArrayList<>();
        for (HudWidget w : reg.hudWidgets()) {
            if (!cfg.isModEnabled(w.modId())) continue;
            scopedHuds.add(w);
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
                searchSettings(query);
                sectionRoots = List.of();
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
                List<HudWidget> modHuds = scopedHuds.stream()
                    .filter(w -> scopedModId.equals(w.modId()))
                    .toList();
                // Skip the redundant top-level category header when a single native category is selected
                String redundantPrefix = allCats ? null : selectedScopedCategory;
                sectionRoots = SettingTreeBuilder.buildTree(filteredSettings, modHuds, false, redundantPrefix);
            }
        } else {
            visibleScopedCategories = List.of();
            var baseLayout = activeCustomMenu != null
                ? activeCustomMenu.layout()
                : CustomMenuManager.defaultLayout();
            var layoutToUse = CustomMenuManager.applyOverrides(baseLayout, cfg.moduleOverrides());
            CustomMenuManager.EvaluationResult eval = CustomMenuManager.evaluateFull(
                layoutToUse, scopedSettings, visibleMods, scopedHuds, CustomMenuManager.isDebugLaunch()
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
                searchSettings(query);
                sectionRoots = List.of();
            } else {
                CustomMenuManager.EvaluatedSection activeSec = findSelectedCustomSection();
                filteredSettings = activeSec != null ? activeSec.entries() : List.of();
                sectionRoots = activeSec != null ? activeSec.roots() : List.of();
            }
        }

        if (resetExpansion) {
            expandedSections.clear();
            if (sectionRoots.size() <= 3) {
                for (var root : sectionRoots) {
                    if (!root.isModule()) {
                        expandedSections.add(root.key());
                    }
                }
            }
        }
        rebuildVisibleRows();
    }

    private static int rowBottomGap(SettingTreeBuilder.VisibleRow row) {
        if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr) {
            return (hdr.isModule() && !hdr.expanded()) ? 4 : 0;
        }
        if (row instanceof SettingTreeBuilder.SettingItemRow item && item.lastInGroup()) {
            return 4;
        }
        if (row instanceof SettingTreeBuilder.NoticeItemRow notice && notice.lastInGroup()) {
            return 4;
        }
        return 0;
    }

    private void rebuildVisibleRows() {
        if (isSearching()) {
            var results = new ArrayList<SettingTreeBuilder.VisibleRow>();
            for (SettingEntry entry : filteredSettings) {
                results.add(new SettingTreeBuilder.SettingItemRow(entry, entry.contextualNameIfAmbiguous(), 0, true, true));
            }
            String phrase = SearchQuery.parse(searchBox.getValue()).text();
            boolean exactSetting = !filteredSettings.isEmpty() && FuzzySearchIndex.titleMatches(filteredSettings.getFirst().name(), phrase);
            boolean hudFirst = !exactSetting && !matchedHuds.isEmpty()
                && HudSearchIndex.prefersHud(searchBox.getValue(), matchedHuds.getFirst());
            int insertAt = hudFirst ? 0 : Math.min(3, results.size());
            for (HudWidget widget : matchedHuds) {
                var notice = new SettingTreeBuilder.NoticeEntry(widget.id(), widget.name(),
                    widget.modName() + "  /  HUD editor", "HUD", ModCatalog.accentColor(widget.modId()), "Open HUD", null, null);
                results.add(insertAt++, new SettingTreeBuilder.NoticeItemRow(notice, 0, true, true, widget));
            }
            visibleRows = results;
        } else {
            visibleRows = SettingTreeBuilder.flatten(sectionRoots, expandedSections, false, true);
        }
        int total = 10;
        for (SettingTreeBuilder.VisibleRow row : visibleRows) {
            total += row.height() + rowBottomGap(row);
            if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr && hdr.depth() == 0 && !hdr.isModule()) {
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
            if ((!root.hideHeader() && root.hasExpandableBody()) || !root.children().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void collectAllKeys(SettingTreeBuilder.SectionNode node, Set<String> out) {
        if (!node.hideHeader() && node.hasExpandableBody()) {
            out.add(node.key());
        }
        for (SettingTreeBuilder.SectionNode child : node.children().values()) {
            collectAllKeys(child, out);
        }
    }

    private int countModules(Iterable<SettingTreeBuilder.SectionNode> nodes) {
        int count = 0;
        for (SettingTreeBuilder.SectionNode n : nodes) {
            if (n.isModule()) count++;
            count += countModules(n.children().values());
        }
        return count;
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
        sidebarHeight = contentHeight + 10;
        int maxSide = Math.max(0, sidebarHeight - sidebarListH);
        sidebarScroll = Math.max(0, Math.min(maxSide, sidebarScroll));

        int availListH = Math.max(40, bodyH - DETAIL_BANNER_H);
        int maxList = Math.max(0, totalRowsHeight - availListH);
        listScroll = Math.max(0, Math.min(maxList, listScroll));

        int totalDropdownItems = 1 + visibleMods.size();
        int maxDropScroll = Math.max(0, totalDropdownItems * DROPDOWN_ROW_H + 8 - dropdownPopupH());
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
        inlineStringBox.setMaxLength(512);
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
        SkyHubTheme.drawFrame(g, panelX, panelY, panelW, panelH);

        // Header bar
        g.fill(panelX + 1, panelY + 1, panelX + panelW - 1, bodyY, SkyHubTheme.SIDEBAR_BG);
        g.horizontalLine(panelX, panelX + panelW - 1, bodyY, SkyHubTheme.BORDER_SUBTLE);

        int pillY = panelY + 7;
        ModEntry scopedMod = isScopedToMod() ? SkyHubRegistry.INSTANCE.mod(scopedModId) : null;
        boolean brandHovered = mouseX >= brandDropX && mouseX <= brandDropX + brandDropW
            && mouseY >= pillY && mouseY <= pillY + 20;
        int brandAccent = scopedMod != null ? ModCatalog.accentColor(scopedMod.modId()) : SkyHubTheme.ACCENT_CYAN;
        SkyHubTheme.drawBox(
            g, brandDropX, pillY, brandDropW, 20,
            (modDropdownOpen || brandHovered) ? SkyHubTheme.CARD_HOVER : SkyHubTheme.CARD_BG,
            (modDropdownOpen || brandHovered) ? brandAccent : SkyHubTheme.BORDER_SUBTLE
        );
        SkyHubTheme.drawIcon(g, brandDropX + 3, pillY + 2, 16);
        String brandText = scopedMod == null ? "SkyHub" : scopedMod.displayName();
        int labelX = brandDropX + 23;
        int labelWidth = brandDropW - 40;
        g.text(font, SkyHubTheme.truncate(font, brandText, labelWidth), labelX, pillY + 6,
            scopedMod == null ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.TEXT_PRIMARY, true);
        if (scopedMod == null) {
            int offset = font.width(brandText) + 5;
            if (labelWidth - offset >= 18) {
                g.text(font, SkyHubTheme.truncate(font, versionLabel, labelWidth - offset),
                    labelX + offset, pillY + 6, SkyHubTheme.TEXT_MUTED, false);
            }
        }
        SkyHubTheme.drawChevron(g, brandDropX + brandDropW - 13, pillY + 7, true, brandAccent);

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
        renderFooter(g, mouseX, mouseY);

        if (!modDropdownOpen && brandHovered) {
            g.setTooltipForNextFrame(font, Component.literal(scopedMod == null ? "SkyHub " + versionLabel + " · Filter by mod" : "Filter by mod"), mouseX, mouseY);
        }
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
        int visible = Math.min(Math.min(DROPDOWN_MAX_VISIBLE, (panelH - 42) / DROPDOWN_ROW_H), total);
        return visible * DROPDOWN_ROW_H + 8;
    }

    private void renderModDropdown(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int dx = brandDropX;
        int dy = panelY + 7 + 20 + 2;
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

                int accent = isSkyHub ? SkyHubTheme.ACCENT_CYAN : ModCatalog.accentColor(mod.modId());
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

                String label = isSkyHub ? "SkyHub" : mod.displayName();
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
                    String ver = versionLabel;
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
        SkyHubTheme.drawScrollThumb(g, dx + dw - 4, dy + 4, dh - 8, totalItems * DROPDOWN_ROW_H, modDropdownScroll);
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
        SkyHubTheme.drawScrollThumb(g, contentX - 3, sidebarListY, sidebarListH, sidebarHeight, sidebarScroll);
    }

    private void renderScopedModCategorySidebarItems(GuiGraphicsExtractor g, int startY, int mouseX, int mouseY) {
        int y = startY;
        boolean searching = isSearching();
        ModEntry mod = SkyHubRegistry.INSTANCE.mod(scopedModId);
        int accent = mod != null ? ModCatalog.accentColor(mod.modId()) : SkyHubTheme.ACCENT_CYAN;

        for (int i = 0; i < visibleScopedCategories.size(); i++) {
            ModCategoryBucket bucket = visibleScopedCategories.get(i);
            if (y + SIDEBAR_ROW_H >= sidebarListY && y <= bodyY + bodyH) {
                boolean selected = !searching && bucket.name().equals(selectedScopedCategory);
                boolean hovered = isSidebarRowHovered(mouseX, mouseY, y);

                if (selected || hovered) {
                    g.fill(panelX + 5, y, contentX - 5, y + SIDEBAR_ROW_H - 2,
                        selected ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_HOVER);
                }
                if (selected) {
                    g.fill(panelX + 5, y, panelX + 8, y + SIDEBAR_ROW_H - 2, accent);
                }

                String countText = String.valueOf(bucket.count());
                int countW = font.width(countText);
                g.text(font, countText, contentX - 10 - countW, y + 6, SkyHubTheme.TEXT_SECONDARY, false);

                int maxNameW = sidebarWidth - 26 - countW;
                String displayName = SkyHubTheme.truncate(font, bucket.name(), maxNameW);
                if (hovered && !modDropdownOpen && !displayName.equals(bucket.name())) {
                    g.setTooltipForNextFrame(font, Component.literal(bucket.name()), mouseX, mouseY);
                }
                g.text(font, displayName, panelX + 12, y + 6,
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
                    g.fill(panelX + 5, y, contentX - 5, y + SIDEBAR_ROW_H - 2,
                        selected ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_HOVER);
                }
                if (selected) {
                    g.fill(panelX + 5, y, panelX + 8, y + SIDEBAR_ROW_H - 2, sec.accentColor());
                }

                String countText = String.valueOf(sec.sidebarCount());
                int countW = font.width(countText);
                int countColor = sec.isWarnings() ? sec.accentColor() : SkyHubTheme.TEXT_SECONDARY;
                g.text(font, countText, contentX - 10 - countW, y + 6, countColor, sec.isWarnings());

                int maxNameW = sidebarWidth - 26 - countW;
                String displayName = SkyHubTheme.truncate(font, sec.title(), maxNameW);
                if (hovered && !modDropdownOpen && !displayName.equals(sec.title())) {
                    g.setTooltipForNextFrame(font, Component.literal(sec.title()), mouseX, mouseY);
                }
                int titleColor = sec.isWarnings()
                    ? (selected ? SkyHubTheme.TEXT_PRIMARY : sec.accentColor())
                    : (selected ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_SECONDARY);
                g.text(font, displayName, panelX + 12, y + 6, titleColor, sec.isWarnings() && selected);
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
        return isScopedToMod() ? SkyHubRegistry.INSTANCE.mod(scopedModId) : null;
    }

    private int displayDepth(SettingTreeBuilder.VisibleRow row) {
        return Math.clamp(row.depth(), 0, 4);
    }

    private int indentStep() {
        return Math.clamp((contentW - 190) / 8, 4, 14);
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
        customTooltipText = null;
        int y = listY + 6 - (int) listScroll;
        int baseRowX = contentX + 6;
        int baseRowW = contentW - 16;

        for (SettingTreeBuilder.VisibleRow row : visibleRows) {
            if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr && hdr.depth() == 0 && !hdr.isModule() && y > listY + 6 - (int) listScroll) {
                y += 4;
            }
            int rowH = row.height();

            if (y + rowH >= listY && y <= listY + listH) {
                int indent = displayDepth(row) * indentStep();
                int rx = baseRowX + indent;
                int rw = baseRowW - indent;

                for (int d = 1; d <= displayDepth(row); d++) {
                    int gx = baseRowX + (d - 1) * indentStep() + 2;
                    g.verticalLine(gx, y, y + rowH, SkyHubTheme.BORDER_MUTED);
                }

                if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr) {
                    int drawH = hdr.isModule() ? rowH : (rowH - 2);
                    boolean hovered = mouseX >= rx && mouseX <= rx + rw
                        && mouseY >= y && mouseY < y + drawH
                        && mouseY >= listY && mouseY < listY + listH;
                    if (hdr.isModule()) {
                        renderModuleCard(g, hdr, rx, y, rw, drawH, hovered, mouseX, mouseY);
                    } else {
                        renderCategoryHeader(g, hdr, rx, y, rw, drawH, hovered);
                    }
                    if (hovered && customTooltipText == null) {
                        ConfigModule mod = hdr.node().module();
                        boolean hasDesc = mod != null && !mod.description().isBlank();
                        if (hasDesc || font.width(hdr.node().title()) > rw - 60) {
                            hoveredHeaderForTooltip = hdr.node();
                        }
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

            y += rowH + rowBottomGap(row);
        }

        g.disableScissor();

        SkyHubTheme.drawScrollThumb(g, panelX + panelW - 5, listY, listH, totalRowsHeight, listScroll);

        Object target = customTooltipText != null ? customTooltipText
            : hoveredHeaderForTooltip != null ? hoveredHeaderForTooltip
            : hoveredForTooltip != null ? hoveredForTooltip : hoveredNoticeForTooltip;
        if (target != tooltipTarget) {
            tooltipTarget = target;
            tooltipSince = System.currentTimeMillis();
        }
        if (editingStringEntry != null || modDropdownOpen) return;
        if (customTooltipText != null) {
            g.setTooltipForNextFrame(font, Component.literal(customTooltipText), mouseX, mouseY);
            return;
        }
        if (System.currentTimeMillis() - tooltipSince < 450) return;
        if (hoveredHeaderForTooltip != null) {
            ConfigModule mod = hoveredHeaderForTooltip.module();
            if (mod != null && !mod.description().isBlank()) {
                List<Component> lines = new ArrayList<>();
                lines.add(Component.literal(hoveredHeaderForTooltip.title()));
                for (var seq : font.split(Component.literal(mod.description()), 240)) {
                    lines.add(Component.literal(extractSeq(seq)));
                }
                g.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY);
            } else {
                g.setTooltipForNextFrame(font, Component.literal(hoveredHeaderForTooltip.title()), mouseX, mouseY);
            }
        } else if (hoveredNoticeForTooltip != null) {
            List<Component> lines = new ArrayList<>();
            lines.add(Component.literal(hoveredNoticeForTooltip.title()));
            if (hoveredNoticeForTooltip.detail() != null && !hoveredNoticeForTooltip.detail().isBlank()) {
                for (var seq : font.split(Component.literal(hoveredNoticeForTooltip.detail()), 260)) {
                    lines.add(Component.literal(extractSeq(seq)));
                }
            }
            g.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY);
        } else if (hoveredForTooltip != null) {
            List<Component> lines = new ArrayList<>();
            lines.add(Component.literal(hoveredForTooltip.name()));
            String path = hoveredForTooltip.modName() + " / " + hoveredForTooltip.breadcrumb();
            for (var seq : font.split(Component.literal(path), 250)) {
                lines.add(Component.literal(extractSeq(seq)));
            }
            if (isSearching()) lines.add(Component.literal("Click the path to open this section").withColor(SkyHubTheme.ACCENT_CYAN & 0xFFFFFF));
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

        String title;
        String subtitle;

        if (isSearching()) {
            title = "Search results";
            var counts = new ArrayList<String>();
            if (!matchedHuds.isEmpty()) counts.add(matchedHuds.size() + (matchedHuds.size() == 1 ? " HUD" : " HUDs"));
            if (!filteredSettings.isEmpty() || counts.isEmpty()) {
                counts.add(filteredSettings.size() + (filteredSettings.size() == 1 ? " setting" : " settings"));
            }
            subtitle = String.join("  ·  ", counts) + (selectedMod == null ? "" : " in " + selectedMod.displayName());
        } else if (selectedMod != null) {
            title = selectedMod.displayName();
            int modCount = countModules(sectionRoots);
            subtitle = (modCount > 0 ? modCount + (modCount == 1 ? " module \u00B7 " : " modules \u00B7 ") : "")
                + selectedMod.settingCount() + " settings"
                + (selectedMod.hudWidgetCount() > 0 ? " \u00B7 " + selectedMod.hudWidgetCount() + " HUDs" : "");
        } else {
            CustomMenuManager.EvaluatedSection sec = findSelectedCustomSection();
            title = sec != null ? sec.title() : (activeCustomMenu != null ? activeCustomMenu.displayName() : "SkyHub");
            int modCount = countModules(sectionRoots);
            String defaultSub = (modCount > 0 ? modCount + (modCount == 1 ? " module \u00B7 " : " modules \u00B7 ") : "")
                + filteredSettings.size() + " settings"
                + (activeCustomMenu != null ? " \u00B7 " + activeCustomMenu.displayName() : "");
            subtitle = (sec != null && !sec.subtitle().isBlank()) ? sec.subtitle() : defaultSub;
        }

        int right = bx + bw - 8;
        int textEnd = right;
        if (!isSearching() && hasCollapsibleSections()) textEnd -= 70;
        if (selectedMod != null && selectedMod.hasNativeMenu()) textEnd -= 54;
        if (selectedMod != null && selectedMod.hasNativeHud()) textEnd -= 46;
        int textWidth = textEnd - bx - 12;
        if (textWidth >= 50) {
            if (selectedMod != null && !isSearching() && font.width(subtitle) > textWidth) {
                subtitle = filteredSettings.size() + " settings";
            }
            g.text(font, SkyHubTheme.truncate(font, title, textWidth), bx + 9, by + 6, SkyHubTheme.TEXT_PRIMARY, true);
            g.text(font, SkyHubTheme.truncate(font, subtitle, textWidth), bx + 9, by + 19, SkyHubTheme.TEXT_SECONDARY, false);
        }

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
                int w = 48;
                int x = right - w;
                boolean hov = mouseX >= x && mouseX <= x + w && mouseY >= by + 7 && mouseY <= by + 27;
                SkyHubTheme.drawPill(g, font, x, by + 7, w, 20, "Menu \u2197",
                    hov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                    hov ? ModCatalog.accentColor(selectedMod.modId()) : SkyHubTheme.BORDER_SUBTLE,
                    SkyHubTheme.TEXT_PRIMARY);
                right = x - 6;
            }
            if (selectedMod.hasNativeHud()) {
                int w = 40;
                int x = right - w;
                boolean hov = mouseX >= x && mouseX <= x + w && mouseY >= by + 7 && mouseY <= by + 27;
                SkyHubTheme.drawPill(g, font, x, by + 7, w, 20, "HUD \u2197",
                    hov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                    hov ? 0xFFA855F7 : SkyHubTheme.BORDER_SUBTLE,
                    SkyHubTheme.TEXT_SECONDARY);
            }
        }
    }

    private record ModuleCardControls(
        int toggleX,
        int toggleW,
        int configX,
        int configW,
        int hudX,
        int hudW,
        int controlsLeft
    ) {
        boolean hasToggle() { return toggleW > 0; }
        boolean hasConfig() { return configW > 0; }
        boolean hasHud() { return hudW > 0; }
    }

    private ModuleCardControls layoutModuleCardControls(SettingTreeBuilder.SectionNode node, int x, int w) {
        int cursor = x + w - 8;
        int toggleX = 0, toggleW = 0;
        int configX = 0, configW = 0;
        int hudX = 0, hudW = 0;

        ConfigModule mod = node.module();
        if (mod != null) {
            if (mod.hasPrimaryToggle() && w >= 140) {
                toggleW = 36;
                toggleX = cursor - toggleW;
                cursor = toggleX - 6;
            }
            if (node.hasExpandableBody() && w >= 115) {
                configW = 18;
                configX = cursor - configW;
                cursor = configX - 5;
            }
            if (mod.hasHud() && w >= 115) {
                hudW = 18;
                hudX = cursor - hudW;
                cursor = hudX - 5;
            }
        }

        return new ModuleCardControls(toggleX, toggleW, configX, configW, hudX, hudW, cursor);
    }

    private String moduleCardSubtitle(SettingTreeBuilder.SectionNode node, ConfigModule mod) {
        if (isViewingWarningsSection() && node.modulePath() != null && !node.modulePath().isBlank()) {
            return node.modulePath();
        }
        if (!mod.description().isBlank()) {
            return mod.description().replaceAll("\\s*[\\r\\n]+\\s*", " ");
        }
        int extraCount = node.expandableEntries().size() + node.children().size();
        List<String> parts = new ArrayList<>(2);
        if (extraCount > 0) {
            parts.add(extraCount + (extraCount == 1 ? " option" : " options"));
        } else if (mod.hasPrimaryToggle()) {
            parts.add("Quick toggle");
        }
        if (mod.hasHud()) {
            int n = mod.hudWidgets().size();
            parts.add(n == 1 ? "HUD" : (n + " HUDs"));
        }
        return String.join(" \u00B7 ", parts);
    }

    private void renderModuleCard(
        GuiGraphicsExtractor g,
        SettingTreeBuilder.SectionHeaderRow hdr,
        int x,
        int y,
        int w,
        int h,
        boolean hovered,
        int mouseX,
        int mouseY
    ) {
        SettingTreeBuilder.SectionNode node = hdr.node();
        ConfigModule mod = node.module();
        boolean located = locatedModuleId != null && locatedModuleId.equals(mod.id());
        boolean active = !mod.hasPrimaryToggle() || mod.isEnabled();

        int bg = hovered ? SkyHubTheme.CARD_HOVER : (hdr.expanded() ? SkyHubTheme.CARD_HOVER : SkyHubTheme.CARD_BG);
        int border = located ? SkyHubTheme.BORDER_ACTIVE
            : (hovered || hdr.expanded()) ? SkyHubTheme.BORDER_SUBTLE
            : SkyHubTheme.BORDER_MUTED;
        SkyHubTheme.drawBox(g, x, y, w, h, bg, border);

        // Left module status stripe: mod accent when enabled (or no master toggle), muted when off, cyan when located
        int stripeColor = located ? SkyHubTheme.ACCENT_CYAN : (active ? node.accentColor() : SkyHubTheme.BORDER_MUTED);
        g.fill(x + 1, y + 1, x + 4, y + h - 1, stripeColor);

        ModuleCardControls ctrls = layoutModuleCardControls(node, x, w);
        int ctrlY = y + (h - 18) / 2;

        if (ctrls.hasToggle()) {
            boolean on = mod.isEnabled();
            int togY = y + (h - 16) / 2;
            boolean togHov = hovered && mouseX >= ctrls.toggleX() && mouseX <= ctrls.toggleX() + ctrls.toggleW()
                && mouseY >= togY && mouseY <= togY + 16;
            int track = on ? SkyHubTheme.ACCENT_GREEN_BG : SkyHubTheme.INPUT_BG;
            int thumb = on ? SkyHubTheme.ACCENT_GREEN : SkyHubTheme.TEXT_MUTED;
            SkyHubTheme.drawBox(g, ctrls.toggleX(), togY, ctrls.toggleW(), 16, track,
                togHov ? SkyHubTheme.ACCENT_CYAN : (on ? SkyHubTheme.ACCENT_GREEN : SkyHubTheme.BORDER_SUBTLE));
            int knobX = on ? (ctrls.toggleX() + 22) : (ctrls.toggleX() + 3);
            g.fill(knobX, togY + 3, knobX + 11, togY + 13, thumb);
            if (togHov) {
                customTooltipText = mod.primaryToggle().name() + ": " + (on ? "ON" : "OFF");
            }
        }

        if (ctrls.hasConfig()) {
            boolean cfgHov = hovered && mouseX >= ctrls.configX() && mouseX <= ctrls.configX() + ctrls.configW()
                && mouseY >= ctrlY && mouseY <= ctrlY + 18;
            SkyHubTheme.drawBox(
                g, ctrls.configX(), ctrlY, ctrls.configW(), 18,
                (hdr.expanded() || cfgHov) ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                (hdr.expanded() || cfgHov) ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_SUBTLE
            );
            SkyHubTheme.drawSettingsIcon(
                g,
                ctrls.configX() + ctrls.configW() / 2,
                ctrlY + 9,
                (hdr.expanded() || cfgHov) ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.TEXT_SECONDARY
            );
            if (cfgHov) {
                int extraCount = node.expandableEntries().size() + node.children().size();
                customTooltipText = hdr.expanded()
                    ? "Hide options"
                    : ("Configure " + extraCount + (extraCount == 1 ? " option" : " options"));
            }
        }

        if (ctrls.hasHud()) {
            boolean hudHov = hovered && mouseX >= ctrls.hudX() && mouseX <= ctrls.hudX() + ctrls.hudW()
                && mouseY >= ctrlY && mouseY <= ctrlY + 18;
            SkyHubTheme.drawBox(
                g, ctrls.hudX(), ctrlY, ctrls.hudW(), 18,
                hudHov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                hudHov ? SkyHubTheme.ACCENT_CYAN : 0xFF7C3AED
            );
            SkyHubTheme.drawPaintBrushIcon(
                g,
                ctrls.hudX() + ctrls.hudW() / 2,
                ctrlY + 9,
                hudHov ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.ACCENT_CYAN
            );
            if (hudHov) {
                int n = mod.hudWidgets().size();
                customTooltipText = n == 1
                    ? ("Edit HUD: " + mod.primaryHud().name())
                    : ("Edit " + n + " linked HUD elements");
            }
        }

        int leftX = x + 10;
        int titleX = leftX;
        String subtitle = moduleCardSubtitle(node, mod);
        int titleY = subtitle.isBlank() ? (y + (h - font.lineHeight) / 2 + 1) : (y + 7);

        if (node.modBadge() != null && ctrls.controlsLeft() - titleX > 90) {
            int bw = SkyHubTheme.drawBadge(g, font, titleX, titleY - 2, node.modBadge(), node.accentColor());
            titleX += bw + 6;
        }

        int maxTitleW = Math.max(24, ctrls.controlsLeft() - titleX - 4);
        g.text(
            font,
            SkyHubTheme.truncate(font, node.title(), maxTitleW),
            titleX,
            titleY,
            active ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_SECONDARY,
            true
        );

        if (!subtitle.isBlank()) {
            int maxSubW = Math.max(24, ctrls.controlsLeft() - leftX - 4);
            g.text(
                font,
                SkyHubTheme.truncate(font, subtitle, maxSubW),
                leftX,
                y + 22,
                SkyHubTheme.TEXT_MUTED,
                false
            );
        }
    }

    private void renderCategoryHeader(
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

        int bg = hovered ? SkyHubTheme.CARD_SELECTED : hdr.expanded() ? SkyHubTheme.CARD_HOVER : SkyHubTheme.CARD_BG;
        g.fill(x, y, x + w, y + h, bg);
        if (hdr.expanded()) {
            g.fill(x, y, x + 2, y + h, node.modBadge() == null ? SkyHubTheme.ACCENT_CYAN : node.accentColor());
        }

        int chevX = x + (isRoot ? 10 : 8);
        int chevY = y + (h - 6) / 2;
        SkyHubTheme.drawChevron(g, chevX, chevY, hdr.expanded(),
            hdr.expanded() ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.TEXT_SECONDARY);

        int textX = chevX + 11;
        if (node.modBadge() != null) {
            int bw = SkyHubTheme.drawBadge(g, font, textX, y + (h - 12) / 2, node.modBadge(), node.accentColor());
            textX += bw + 6;
        }

        int modCount = countModules(node.children().values());
        String countLabel = modCount > 0
            ? (modCount + (modCount == 1 ? " mod" : " mods"))
            : String.valueOf(node.totalSettings());
        int countW = font.width(countLabel);
        int countPillX = x + w - countW - 9;
        int textY = y + (h - font.lineHeight) / 2 + 1;
        g.text(font, countLabel, countPillX, textY, SkyHubTheme.TEXT_MUTED, false);

        int maxTitleW = Math.max(24, countPillX - textX - 8);
        String renderedTitle = SkyHubTheme.truncate(font, node.title(), maxTitleW);
        g.text(
            font,
            renderedTitle,
            textX,
            textY,
            isRoot ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_SECONDARY,
            isRoot
        );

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

        if (row.widget() == null || visibleRows.get(selectedResult) == row) {
            g.fill(x + 1, y + 2, x + 4, y + h - 2, row.widget() == null ? notice.accentColor() : SkyHubTheme.ACCENT_CYAN);
        }

        int actionAreaW = (notice.actionLabel() != null && !notice.actionLabel().isBlank()) ? 98 : 8;
        int curX = x + 10;
        int titleX = curX;
        int titleY = (notice.detail() == null || notice.detail().isBlank()) ? (y + (h - font.lineHeight) / 2 + 1) : (y + 6);

        if (notice.badge() != null && !notice.badge().isBlank()) {
            int bw = SkyHubTheme.drawBadge(g, font, titleX, titleY - 2, notice.badge(), notice.accentColor());
            titleX += bw + 6;
        }

        int maxTitleW = Math.max(60, w - (titleX - x) - actionAreaW - 8);
        drawResultText(g, SkyHubTheme.truncate(font, notice.title(), maxTitleW), titleX, titleY, SkyHubTheme.TEXT_PRIMARY);

        if (notice.detail() != null && !notice.detail().isBlank()) {
            int maxDetailW = Math.max(60, w - (curX - x) - actionAreaW - 8);
            String cleanDetail = notice.detail().replaceAll("\\s*[\\r\\n]+\\s*", " ");
            drawResultText(g, SkyHubTheme.truncate(font, cleanDetail, maxDetailW), curX, y + 20, SkyHubTheme.TEXT_MUTED);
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

    private static int fieldWidth(int width) {
        return Math.min(120, width * 2 / 5);
    }

    private static int sliderWidth(int width) {
        return Math.clamp(width / 2 - 48, 40, 84);
    }

    private static int controlWidth(SettingEntry entry, int w) {
        int controlAreaW = switch (entry.type()) {
            case BOOLEAN -> 44;
            case COLOR -> 78;
            case ACTION -> 64;
            case ENUM, STRING -> fieldWidth(w);
            case INT, FLOAT, DOUBLE -> sliderWidth(w) + 38;
        };
        if (entry.isModified()) controlAreaW += 23;
        return controlAreaW;
    }

    private void drawResultText(GuiGraphicsExtractor g, String text, int x, int y, int color) {
        if (!isSearching() || searchHighlight == null) {
            g.text(font, text, x, y, color, false);
            return;
        }
        var matcher = searchHighlight.matcher(text);
        if (!matcher.find()) {
            g.text(font, text, x, y, color, false);
            return;
        }
        var line = Component.empty();
        int end = 0;
        do {
            line.append(text.substring(end, matcher.start()));
            line.append(Component.literal(matcher.group()).withColor(SkyHubTheme.ACCENT_CYAN & 0xFFFFFF));
            end = matcher.end();
        } while (matcher.find());
        g.text(font, line.append(text.substring(end)), x, y, color, false);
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

        g.fill(x, y, x + w, y + h, hovered ? SkyHubTheme.CARD_HOVER : SkyHubTheme.CARD_BG);
        g.verticalLine(x, y, y + h - 1, SkyHubTheme.BORDER_MUTED);
        g.verticalLine(x + w - 1, y, y + h - 1, SkyHubTheme.BORDER_MUTED);
        if (item.firstInGroup()) {
            g.horizontalLine(x, x + w - 1, y, SkyHubTheme.BORDER_MUTED);
        } else {
            g.horizontalLine(x + 10, x + w - 10, y, SkyHubTheme.BORDER_MUTED);
        }
        if (item.lastInGroup()) {
            g.horizontalLine(x, x + w - 1, y + h - 1, SkyHubTheme.BORDER_MUTED);
        }

        boolean selected = isSearching() ? visibleRows.get(selectedResult) == item : locatedEntry == entry;
        if (selected) g.fill(x, y + 1, x + 3, y + h - 1, SkyHubTheme.ACCENT_CYAN);

        int curX = x + 10;
        int controlAreaW = controlWidth(entry, w);
        int titleX = curX;
        String detail = isSearching() ? entry.modName() + "  /  " + entry.breadcrumb() : entry.description();
        int titleY = detail.isBlank() ? (y + (h - font.lineHeight) / 2 + 1) : (y + 6);
        if (resolveActiveSingleMod() == null && w - controlAreaW > 145) {
            String badge = ModCatalog.shortLabel(entry.modId(), entry.modName());
            int bw = SkyHubTheme.drawBadge(g, font, titleX, titleY - 2, badge, ModCatalog.accentColor(entry.modId()));
            titleX += bw + 5;
        }

        int leftTextMaxW = w - (titleX - x) - controlAreaW - 14;

        // Title line
        String title = SkyHubTheme.truncate(font, item.displayTitle(), leftTextMaxW);
        drawResultText(g, title, titleX, titleY, SkyHubTheme.TEXT_PRIMARY);

        // Description line (if present; flatten newlines so they don't render as missing-glyph boxes)
        if (!detail.isBlank()) {
            int descMaxW = w - (curX - x) - controlAreaW - 14;
            String singleLineDesc = detail.replaceAll("\\s*[\\r\\n]+\\s*", " ");
            drawResultText(g, SkyHubTheme.truncate(font, singleLineDesc, descMaxW), curX, y + 20, SkyHubTheme.TEXT_MUTED);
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
                int bx = ctrlRight - 36;
                int track = on ? SkyHubTheme.ACCENT_GREEN_BG : SkyHubTheme.INPUT_BG;
                int thumb = on ? SkyHubTheme.ACCENT_GREEN : SkyHubTheme.TEXT_MUTED;
                SkyHubTheme.drawBox(g, bx, ctrlY + 2, 36, 16, track, hovered ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_SUBTLE);
                int knob = on ? bx + 22 : bx + 3;
                g.fill(knob, ctrlY + 5, knob + 11, ctrlY + 15, thumb);
            }
            case ENUM -> {
                int bw = fieldWidth(w);
                int bx = ctrlRight - bw;
                String val = SkyHubTheme.truncate(font, "\u25C2 " + entry.formattedValue() + " \u25B8", bw - 8);
                SkyHubTheme.drawPill(g, font, bx, ctrlY, bw, 20, val,
                    SkyHubTheme.PANEL_BG, SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.ACCENT_CYAN);
            }
            case INT, FLOAT, DOUBLE -> {
                int minusW = 16;
                int plusW = 16;
                int sliderW = sliderWidth(w);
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
                        SkyHubTheme.withAlpha(ModCatalog.accentColor(entry.modId()), 0x66));
                }
                g.centeredText(font, entry.formattedValue(), sliderX + sliderW / 2, ctrlY + 6, SkyHubTheme.TEXT_PRIMARY);
            }
            case STRING -> {
                int bw = fieldWidth(w);
                int bx = ctrlRight - bw;
                if (editingStringEntry == entry && inlineStringBox != null) {
                    inlineStringBox.setX(bx);
                    inlineStringBox.setY(ctrlY + 1);
                    inlineStringBox.setWidth(bw);
                } else {
                    String preview = entry.isSecret() ? entry.formattedValue() : entry.getStringValue();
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
        int cy = listY + (listH - 96) / 2;

        if (!isSearching() && selectedMod != null && selectedMod.settingCount() == 0) {
            int cardW = Math.min(340, contentW - 20);
            int cardH = 96;
            int cardX = cx - cardW / 2;
            SkyHubTheme.drawBox(g, cardX, cy, cardW, cardH, SkyHubTheme.CARD_BG, SkyHubTheme.BORDER_SUBTLE);
            g.centeredText(font, SkyHubTheme.truncate(font, selectedMod.displayName(), cardW - 12), cx, cy + 14, SkyHubTheme.TEXT_PRIMARY);
            String detail = SkyHubTheme.truncate(font, selectedMod.statusDetail(), cardW - 24);
            g.centeredText(font, detail, cx, cy + 30, SkyHubTheme.TEXT_SECONDARY);

            if (selectedMod.hasNativeMenu()) {
                int bw = 160;
                int bx = cx - bw / 2;
                int by = cy + 54;
                boolean hov = mouseX >= bx && mouseX <= bx + bw && mouseY >= by && mouseY <= by + 24;
                SkyHubTheme.drawPill(g, font, bx, by, bw, 24, "Open Native Menu \u2197",
                    hov ? SkyHubTheme.withAlpha(ModCatalog.accentColor(selectedMod.modId()), 0x55) : SkyHubTheme.withAlpha(ModCatalog.accentColor(selectedMod.modId()), 0x33),
                    ModCatalog.accentColor(selectedMod.modId()),
                    SkyHubTheme.TEXT_PRIMARY);
            }
        } else {
            g.centeredText(font, isSearching() ? "No settings or HUDs matched." : "No settings matched.", cx, cy + 16, SkyHubTheme.TEXT_SECONDARY);
            String hint = isSearching() ? (isScopedToMod() ? "Try fewer words or choose SkyHub for all mods."
                : "Try fewer words or remove the @mod filter.") : "Try another search or category.";
            g.centeredText(font, SkyHubTheme.truncate(font, hint, contentW - 12), cx, cy + 32, SkyHubTheme.TEXT_MUTED);
        }
    }

    private void openHudEditor() {
        ModEntry mod = resolveActiveSingleMod();
        String filter = mod != null && mod.hudWidgetCount() > 0 ? mod.modId() : null;
        minecraft.gui.setScreen(new UnifiedHudCanvasScreen(this, filter));
    }

    private void renderFooter(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        int fy = panelY + panelH - FOOTER_H;
        g.fill(panelX + 1, fy, panelX + panelW - 1, fy + FOOTER_H - 1, SkyHubTheme.SIDEBAR_BG);
        g.horizontalLine(panelX, panelX + panelW - 1, fy, SkyHubTheme.BORDER_SUBTLE);
        boolean toast = System.currentTimeMillis() < toastExpiresAt && !toastMessage.isBlank();
        String message = toast ? toastMessage : isSearching()
            ? "↑ ↓ Select  ·  Enter Open  ·  Esc Clear" : filteredSettings.size() + " settings";
        g.text(font, SkyHubTheme.truncate(font, message, panelW - 174), panelX + 9, fy + 9,
            toast ? SkyHubTheme.ACCENT_GREEN : SkyHubTheme.TEXT_MUTED, false);
        int x = panelX + panelW - 158;
        footerButton(g, x, fy + 4, 78, "Preferences", mouseX, mouseY);
        footerButton(g, x + 82, fy + 4, 70, "HUD  [Tab]", mouseX, mouseY);
    }

    private void footerButton(GuiGraphicsExtractor g, int x, int y, int w, String label, int mx, int my) {
        boolean hover = !modDropdownOpen && mx >= x && mx < x + w && my >= y && my < y + 18;
        SkyHubTheme.drawPill(g, font, x, y, w, 18, label, hover ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_BG,
            hover ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.TEXT_PRIMARY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
        double mx = event.x();
        double my = event.y();
        int button = event.button();

        // 0. Open brand/mod dropdown intercepts clicks first
        if (modDropdownOpen) {
            int dx = brandDropX;
            int dy = panelY + 7 + 20 + 2;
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
            return true;
        }

        int fx = panelX + panelW - 158;
        int fy = panelY + panelH - FOOTER_H + 4;
        if (button == InputConstants.MOUSE_BUTTON_LEFT && my >= fy && my < fy + 18 && mx >= fx && mx < fx + 152) {
            closeInlineStringEditor(true);
            if (mx < fx + 78) minecraft.gui.setScreen(parent instanceof SkyHubSettingsScreen ? parent : new SkyHubSettingsScreen(this));
            else if (mx >= fx + 82) openHudEditor();
            return true;
        }

        // 1. Header brand dropdown & reload button
        int pillY = panelY + 7;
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
                SkyHubRegistry.INSTANCE.refresh();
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
                    int w = 48;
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
                    int w = 40;
                    int x = right - w;
                    if (mx >= x && mx <= x + w) {
                        closeInlineStringEditor(true);
                        if (!NativeMenuLauncher.openNativeHud(selectedMod)) {
                            showToast("HUD requires being in-world");
                        }
                        return true;
                    }
                }
            }
        }

        // 5. Fallback big button when selected mod has 0 settings
        if (!isSearching() && selectedMod != null && selectedMod.settingCount() == 0 && visibleRows.isEmpty() && selectedMod.hasNativeMenu()) {
            int cx = contentX + contentW / 2;
            int cy = listY + (listH - 96) / 2;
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
            int baseRowX = contentX + 6;
            int baseRowW = contentW - 16;
            int y = listY + 6 - (int) listScroll;

            for (SettingTreeBuilder.VisibleRow row : visibleRows) {
                if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr && hdr.depth() == 0 && !hdr.isModule() && y > listY + 6 - (int) listScroll) {
                    y += 4;
                }
                int rowH = row.height();
                int indent = displayDepth(row) * indentStep();
                int rx = baseRowX + indent;
                int rw = baseRowW - indent;

                if (my >= y && my < y + rowH && mx >= rx && mx <= rx + rw) {
                    if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr) {
                        closeInlineStringEditor(true);
                        if (button != InputConstants.MOUSE_BUTTON_LEFT) return false;
                        SettingTreeBuilder.SectionNode node = hdr.node();
                        ConfigModule mod = node.module();
                        if (mod != null) {
                            int ctrlY = y + (rowH - 18) / 2;
                            int togY = y + (rowH - 16) / 2;
                            ModuleCardControls ctrls = layoutModuleCardControls(node, rx, rw);
                            if (ctrls.hasHud() && mx >= ctrls.hudX() && mx <= ctrls.hudX() + ctrls.hudW()
                                && my >= ctrlY && my <= ctrlY + 18) {
                                openModuleHudEditor(mod);
                                return true;
                            }
                            if (ctrls.hasToggle() && mx >= ctrls.toggleX() && mx <= ctrls.toggleX() + ctrls.toggleW()
                                && my >= togY && my <= togY + 16) {
                                toggleModuleWithToast(mod);
                                return true;
                            }
                            if (ctrls.hasConfig() && mx >= ctrls.configX() && mx <= ctrls.configX() + ctrls.configW()
                                && my >= ctrlY && my <= ctrlY + 18) {
                                toggleSectionExpanded(node.key());
                                return true;
                            }
                            // Clicking the module card body: expand if it has extra options, else toggle or open HUD directly
                            if (hdr.hasExpandableSettings()) {
                                toggleSectionExpanded(node.key());
                            } else if (mod.hasPrimaryToggle()) {
                                toggleModuleWithToast(mod);
                            } else if (mod.hasHud()) {
                                openModuleHudEditor(mod);
                            }
                            return true;
                        }
                        if (!isSearching()) {
                            toggleSectionExpanded(node.key());
                        }
                        return true;
                    } else if (row instanceof SettingTreeBuilder.NoticeItemRow noticeRow) {
                        closeInlineStringEditor(true);
                        if (noticeRow.widget() != null && button == InputConstants.MOUSE_BUTTON_LEFT) {
                            selectedResult = visibleRows.indexOf(noticeRow);
                            openHudResult(noticeRow.widget());
                            return true;
                        }
                        return handleNoticeRowClick(noticeRow.notice(), rx, y, rw, rowH, mx, my, button);
                    } else if (row instanceof SettingTreeBuilder.SettingItemRow item) {
                        if (isSearching() && button == InputConstants.MOUSE_BUTTON_LEFT && my >= y + 18 && mx >= rx + 10
                            && mx < rx + rw - controlWidth(item.entry(), rw) - 14) {
                            locateResult(item.entry());
                            return true;
                        }
                        return handleSettingRowClick(item.entry(), rx, y, rw, rowH, mx, my, button);
                    }
                }

                y += rowH + rowBottomGap(row);
            }
        }

        closeInlineStringEditor(true);
        return false;
    }

    private void openHudResult(HudWidget widget) {
        closeInlineStringEditor(true);
        minecraft.gui.setScreen(UnifiedHudCanvasScreen.forWidget(this, widget));
    }

    private void openModuleHudEditor(ConfigModule module) {
        closeInlineStringEditor(true);
        locatedModuleId = module.id();
        minecraft.gui.setScreen(UnifiedHudCanvasScreen.forModule(this, module));
    }

    private void applyFocusModule(ConfigModule target) {
        if (target == null) return;
        closeInlineStringEditor(true);
        if (isSearching()) {
            searchBox.setValue("");
        }
        setFocused(null);
        locatedEntry = null;
        locatedModuleId = target.id();

        // Try locating the module inside the active SkyHub custom/default layout first
        scopedModId = null;
        rebuildFilteredViews(false);

        for (int i = 0; i < customSections.size(); i++) {
            CustomMenuManager.EvaluatedSection sec = customSections.get(i);
            Set<String> expanded = new HashSet<>();
            SettingTreeBuilder.SectionNode matched = SettingTreeBuilder.expandPathToModule(sec.roots(), target, expanded);
            if (matched != null) {
                selectedCustomSectionId = sec.id();
                sectionRoots = sec.roots();
                filteredSettings = sec.entries();
                expandedSections.clear();
                expandedSections.addAll(expanded);
                sidebarScroll = Math.max(0, (i + 1) * SIDEBAR_ROW_H + 10 - sidebarListH);
                rebuildVisibleRows();
                scrollToSectionNode(matched);
                return;
            }
        }

        // Fallback: scope directly to the owning mod and expand the module there
        String fallbackModId = !target.modId().isBlank()
            ? target.modId()
            : (!target.settings().isEmpty() ? target.settings().getFirst().modId() : null);
        if (fallbackModId != null && !fallbackModId.isBlank()) {
            scopedModId = fallbackModId;
            selectedScopedCategory = !target.settings().isEmpty()
                ? target.settings().getFirst().category().trim()
                : "All Settings";
            rebuildFilteredViews(true);
            SettingTreeBuilder.SectionNode matched = SettingTreeBuilder.expandPathToModule(sectionRoots, target, expandedSections);
            rebuildVisibleRows();
            if (matched != null) {
                scrollToSectionNode(matched);
            }
        }
    }

    private void toggleSectionExpanded(String key) {
        if (!expandedSections.remove(key)) {
            expandedSections.add(key);
        }
        rebuildVisibleRows();
    }

    private void toggleModuleWithToast(ConfigModule mod) {
        if (mod.toggleEnabled()) {
            showToast(mod.title() + ": " + (mod.isEnabled() ? "ON" : "OFF")
                + (mod.modName().isBlank() ? "" : " \u00B7 Saved to " + mod.modName()));
        }
    }

    private void scrollToSectionNode(SettingTreeBuilder.SectionNode targetNode) {
        int top = 6;
        for (var row : visibleRows) {
            if (row instanceof SettingTreeBuilder.SectionHeaderRow header && header.depth() == 0 && !header.isModule() && top > 6) top += 4;
            if (row instanceof SettingTreeBuilder.SectionHeaderRow header && header.node() == targetNode) {
                listScroll = Math.max(0, top - Math.max(12, listH / 5.0));
                clampScrolls();
                return;
            }
            top += row.height() + rowBottomGap(row);
        }
    }

    private void locateResult(SettingEntry entry) {
        closeInlineStringEditor(true);
        scopedModId = entry.modId();
        selectedScopedCategory = entry.category().trim();
        sidebarScroll = 0;
        expandedSections.clear();
        searchBox.setValue("");
        setFocused(null);
        locatedEntry = entry;
        locatedModuleId = null;
        for (int i = 0; i < visibleScopedCategories.size(); i++) {
            if (visibleScopedCategories.get(i).name().equals(selectedScopedCategory)) {
                sidebarScroll = (i + 1) * SIDEBAR_ROW_H + 10 - sidebarListH;
                break;
            }
        }
        SettingTreeBuilder.expandPath(sectionRoots, entry, expandedSections);
        rebuildVisibleRows();
        int top = 6;
        for (var row : visibleRows) {
            if (row instanceof SettingTreeBuilder.SectionHeaderRow header && header.depth() == 0 && !header.isModule() && top > 6) top += 4;
            if (row instanceof SettingTreeBuilder.SettingItemRow item && item.entry() == entry) {
                listScroll = top - (listH - row.height()) / 2.0;
                clampScrolls();
                break;
            }
            if (row instanceof SettingTreeBuilder.SectionHeaderRow header && header.isModule()
                && header.node().module().hasPrimaryToggle()
                && header.node().module().primaryToggle().id().equals(entry.id())) {
                locatedModuleId = header.node().module().id();
                listScroll = top - (listH - row.height()) / 2.0;
                clampScrolls();
                break;
            }
            top += row.height() + rowBottomGap(row);
        }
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
        if (button != InputConstants.MOUSE_BUTTON_LEFT) return false;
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
            ModEntry mod = SkyHubRegistry.INSTANCE.mod(notice.targetModId());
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
            if (button == InputConstants.MOUSE_BUTTON_LEFT && mx >= resetX && mx <= resetX + 18 && my >= ctrlY && my <= ctrlY + 20) {
                closeInlineStringEditor(false);
                if (entry.reset()) {
                    showToast("Reset " + entry.name() + " (" + entry.modName() + ")");
                }
                return true;
            }
            ctrlRight = resetX - 5;
        }

        boolean inCtrlY = my >= ctrlY && my <= ctrlY + 20;

        // Right-click only interacts with the ENUM cycle button (to step backward).
        if (button != InputConstants.MOUSE_BUTTON_LEFT
            && !(button == InputConstants.MOUSE_BUTTON_RIGHT && entry.type() == dev.uniconfig.api.SettingType.ENUM)) {
            return false;
        }

        switch (entry.type()) {
            case BOOLEAN -> {
                closeInlineStringEditor(true);
                if (entry.toggle()) {
                    showToast(entry.name() + ": " + entry.formattedValue() + " \u00B7 Saved to " + entry.modName());
                }
                return true;
            }
            case ENUM -> {
                int bw = fieldWidth(rowW);
                int bx = ctrlRight - bw;
                if (!inCtrlY || mx < bx || mx > bx + bw) {
                    closeInlineStringEditor(true);
                    return false;
                }
                closeInlineStringEditor(true);
                int delta = (button == InputConstants.MOUSE_BUTTON_RIGHT) ? -1 : 1;
                if (entry.cycleEnum(delta)) {
                    showToast(entry.name() + ": " + entry.formattedValue() + " \u00B7 Saved to " + entry.modName());
                }
                return true;
            }
            case INT, FLOAT, DOUBLE -> {
                closeInlineStringEditor(true);
                if (!inCtrlY) return false;
                int plusX = ctrlRight - 16;
                int sliderW = sliderWidth(rowW);
                int sliderX = plusX - 3 - sliderW;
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
                if (mx >= sliderX && mx <= sliderX + sliderW) {
                    draggingSliderEntry = entry;
                    draggingSliderX = sliderX;
                    draggingSliderW = sliderW;
                    updateDraggedSlider(mx);
                    return true;
                }
                return false;
            }
            case STRING -> {
                int bw = fieldWidth(rowW);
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
            int dy = panelY + 7 + 20 + 2;
            int dw = dropdownPopupW();
            int dh = dropdownPopupH();
            if (mouseX >= dx && mouseX <= dx + dw && mouseY >= dy && mouseY <= dy + dh) {
                modDropdownScroll -= scrollY * 20.0;
                clampScrolls();
                return true;
            }
        }
        if (modDropdownOpen) return true;
        if (mouseX >= panelX && mouseX < contentX && mouseY >= sidebarListY && mouseY < bodyY + bodyH) {
            sidebarScroll -= scrollY * 22.0;
            clampScrolls();
            return true;
        }
        if (mouseX >= contentX && mouseX < panelX + panelW && mouseY >= listY && mouseY < listY + listH) {
            closeInlineStringEditor(true);
            listScroll -= scrollY * 32.0;
            clampScrolls();
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private void revealSelectedResult() {
        int stride = visibleRows.getFirst().height() + 4;
        int top = selectedResult * stride;
        listScroll = Math.max(top + 6 + stride - (bodyH - DETAIL_BANNER_H), Math.min(listScroll, top));
        clampScrolls();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (modDropdownOpen && key == InputConstants.KEY_ESCAPE) {
            modDropdownOpen = false;
            return true;
        }
        if (inlineStringBox != null && inlineStringBox.isFocused()) {
            if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) {
                closeInlineStringEditor(true);
                return true;
            }
            if (key == InputConstants.KEY_ESCAPE) {
                closeInlineStringEditor(false);
                return true;
            }
            return super.keyPressed(event);
        }

        if (!modDropdownOpen && isSearching() && !visibleRows.isEmpty()) {
            if (key == InputConstants.KEY_DOWN || key == InputConstants.KEY_UP) {
                selectedResult = Math.clamp(selectedResult + (key == InputConstants.KEY_DOWN ? 1 : -1), 0, visibleRows.size() - 1);
                revealSelectedResult();
                return true;
            }
            if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) {
                var row = visibleRows.get(selectedResult);
                if (row instanceof SettingTreeBuilder.SettingItemRow item) locateResult(item.entry());
                if (row instanceof SettingTreeBuilder.NoticeItemRow hud && hud.widget() != null) openHudResult(hud.widget());
                return true;
            }
        }

        if (key == InputConstants.KEY_ESCAPE && isSearching()) {
            searchBox.setValue("");
            return true;
        }
        if (key == InputConstants.KEY_TAB) {
            modDropdownOpen = false;
            openHudEditor();
            return true;
        }
        if (key == InputConstants.KEY_F && (event.modifiers() & (InputConstants.MOD_CONTROL | InputConstants.MOD_SUPER)) != 0) {
            setFocused(searchBox);
            searchBox.moveCursorToEnd(false);
            searchBox.setHighlightPos(0);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (modDropdownOpen) return true;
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
