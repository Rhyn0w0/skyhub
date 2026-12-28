package dev.skyhub.ui;

import dev.skyhub.config.SkyHubConfig;
import dev.skyhub.model.FeatureCategory;
import dev.skyhub.model.ModCatalog;
import dev.skyhub.registry.FuzzySearchIndex;
import dev.skyhub.registry.HudSearchIndex;
import dev.skyhub.registry.SkyHubRegistry;
import dev.uniconfig.api.ConfigModule;
import dev.uniconfig.api.HudWidget;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class UnifiedHudCanvasScreen extends Screen {
    private static final int SNAP_THRESHOLD_PX = 5;
    private static final int TOOLBAR_H = 30;
    private static final int DROPDOWN_ROW_H = 20;
    private static final int DROPDOWN_MAX_VISIBLE = 10;

    private enum OpenDropdown {
        NONE, MOD, TYPE, VISIBILITY
    }

    public enum VisibilityFilter {
        ALL("All HUDs", SkyHubTheme.ACCENT_CYAN),
        ACTIVE("Active", SkyHubTheme.ACCENT_GREEN),
        DISABLED("Disabled", SkyHubTheme.ACCENT_AMBER);

        private final String label;
        private final int accentColor;

        VisibilityFilter(String label, int accentColor) {
            this.label = label;
            this.accentColor = accentColor;
        }

        public String label() { return label; }
        public int accentColor() { return accentColor; }
    }

    private record DropdownItem(
        String modId,
        FeatureCategory category,
        VisibilityFilter visibility,
        String label,
        int count,
        int accentColor
    ) {
    }

    private static final String[][] HELP_ROWS = {
        { "Type to search", "Enter to select" },
        { "Drag widget",   "Move position" },
        { "Drag corners",  "Resize scale" },
        { "Arrow keys",    "Nudge 1px (Shift: 5px)" },
        { "Hold Shift",    "Bypass snap guides" },
        { "Right-click",   "Toggle widget ON/OFF" },
        { "Tab",           "Back to Settings Hub" },
        { "Esc",           "Save & close" }
    };

    private final Screen returnScreen;

    private String filterModId = null; // null = All Mods
    private FeatureCategory filterType = null; // null = All Types
    private VisibilityFilter visibilityFilter = VisibilityFilter.ALL;
    private final boolean snapEnabled;

    private OpenDropdown openDropdown = OpenDropdown.NONE;
    private double dropdownScroll = 0;

    private HudWidget selectedWidget = null;
    private boolean dragFromList;
    private HudWidget draggingWidget = null;
    private int dragOffsetX = 0;
    private int dragOffsetY = 0;
    private HudWidget resizingWidget = null;
    private HudSnapEngine.ResizeCorner resizeCorner = null;
    private int resizeAnchorX = 0;
    private int resizeAnchorY = 0;
    private List<HudSnapEngine.SnapGuide> activeGuides = List.of();

    private List<HudWidget> visibleWidgets = List.of();
    private final List<HudWidget> previews = new ArrayList<>();
    private List<DropdownItem> modDropdownItems = List.of();
    private List<DropdownItem> typeDropdownItems = List.of();
    private List<DropdownItem> visibilityDropdownItems = List.of();

    private String toast = "";
    private long toastUntil = 0L;

    // Toolbar button positions
    private static final int FOOTER = 38;
    private static final int ROW = 26;
    private static final int LIST_TOP = TOOLBAR_H + 32;
    private int sidebar;
    private HudViewport view;
    private String widgetQuery = "";
    private HudWidget linkedWidget;
    private ConfigModule linkedModule;
    private Map<String, ConfigModule> modulesByHudId = Map.of();
    private HudSearchIndex widgetIndex;
    private List<HudWidget> widgetMatches = List.of();
    private int listScroll;
    private boolean searching;
    private boolean expanded;
    private int backBtnX, backBtnW;
    private int modDropX, modDropW;
    private int typeDropX, typeDropW;
    private int visDropX, visDropW;
    private int helpBtnX, helpBtnSize;
    private int doneBtnX, doneBtnW;

    public UnifiedHudCanvasScreen(Screen returnScreen) {
        this(returnScreen, null);
    }

    UnifiedHudCanvasScreen(Screen returnScreen, String initialModId) {
        super(Component.translatable("skyhub.hud.title"));
        this.filterModId = initialModId;
        this.returnScreen = returnScreen;
        this.snapEnabled = SkyHubConfig.get().hudSnappingDefault();
    }

    static UnifiedHudCanvasScreen forWidget(Screen parent, HudWidget widget) {
        var screen = new UnifiedHudCanvasScreen(parent, widget.modId());
        screen.widgetQuery = widget.name();
        screen.linkedWidget = widget;
        screen.selectedWidget = widget;
        return screen;
    }

    static UnifiedHudCanvasScreen forModule(Screen parent, ConfigModule module) {
        String initialMod = (module.isCrossMod() || module.modId().isBlank()) ? null : module.modId();
        var screen = new UnifiedHudCanvasScreen(parent, initialMod);
        screen.linkedModule = module;
        screen.widgetQuery = module.title();
        screen.selectedWidget = module.primaryHud();
        return screen;
    }

    private ConfigModule linkedModuleFor(HudWidget widget) {
        if (widget == null) return null;
        if (linkedModule != null && linkedModule.hudWidgets().stream().anyMatch(w -> w.id().equals(widget.id()))) {
            return linkedModule;
        }
        return modulesByHudId.get(widget.id());
    }

    private void openModuleConfig(ConfigModule module) {
        if (module == null) return;
        openDropdown = OpenDropdown.NONE;
        saveAllDirty();
        if (returnScreen instanceof SkyHubScreen hub) {
            hub.focusModule(module);
            minecraft.gui.setScreen(hub);
        } else {
            minecraft.gui.setScreen(SkyHubScreen.forModule(returnScreen, module));
        }
    }

    @Override
    protected void init() {
        SkyHubRegistry.INSTANCE.ensureInitialized();
        rebuildVisibleWidgets();
        clampDropdownScroll();
    }

    private boolean matchesVisibility(HudWidget w, VisibilityFilter filter) {
        return switch (filter) {
            case ALL -> true;
            case ACTIVE -> w.isEnabled();
            case DISABLED -> !w.isEnabled();
        };
    }

    private void rebuildVisibleWidgets() {
        SkyHubConfig cfg = SkyHubConfig.get();
        if (filterModId != null && !cfg.isModEnabled(filterModId)) {
            filterModId = null;
        }

        List<HudWidget> all = SkyHubRegistry.INSTANCE.hudWidgets();

        Map<String, String> modNames = new LinkedHashMap<>();
        Map<String, Integer> modCounts = new LinkedHashMap<>();
        int totalForModMenu = 0;

        Map<FeatureCategory, Integer> typeCounts = new EnumMap<>(FeatureCategory.class);
        int totalForTypeMenu = 0;

        int visAllCount = 0;
        int visActiveCount = 0;
        int visDisabledCount = 0;

        List<HudWidget> filtered = new ArrayList<>();
        for (HudWidget w : all) {
            if (!cfg.isModEnabled(w.modId())) continue;
            FeatureCategory wType = FeatureCategory.classify(w);
            boolean modOk = filterModId == null || filterModId.equals(w.modId());
            boolean typeOk = filterType == null || wType == filterType;
            boolean visOk = matchesVisibility(w, visibilityFilter);

            if (typeOk && visOk) {
                modNames.putIfAbsent(w.modId(), w.modName());
                modCounts.merge(w.modId(), 1, Integer::sum);
                totalForModMenu++;
            }

            if (modOk && visOk) {
                typeCounts.merge(wType, 1, Integer::sum);
                totalForTypeMenu++;
            }

            if (modOk && typeOk) {
                visAllCount++;
                if (w.isEnabled()) visActiveCount++;
                else visDisabledCount++;
            }

            if (modOk && typeOk && visOk) {
                filtered.add(w);
            }
        }

        List<Map.Entry<String, String>> sortedMods = new ArrayList<>(modNames.entrySet());
        sortedMods.sort(Comparator
            .comparing((Map.Entry<String, String> e) -> !cfg.isModFavorite(e.getKey()))
            .thenComparingInt(e -> ModCatalog.sortPriority(e.getKey()))
            .thenComparing(Map.Entry::getValue, String.CASE_INSENSITIVE_ORDER));

        List<DropdownItem> modItems = new ArrayList<>();
        modItems.add(new DropdownItem(null, null, null, "All Mods", totalForModMenu, SkyHubTheme.ACCENT_CYAN));
        for (Map.Entry<String, String> e : sortedMods) {
            String display = cfg.isModFavorite(e.getKey()) ? ("\u2605 " + e.getValue()) : e.getValue();
            modItems.add(new DropdownItem(
                e.getKey(), null, null, display,
                modCounts.getOrDefault(e.getKey(), 0),
                ModCatalog.accentColor(e.getKey())
            ));
        }
        modDropdownItems = modItems;

        List<DropdownItem> typeItems = new ArrayList<>();
        typeItems.add(new DropdownItem(null, null, null, "All Types", totalForTypeMenu, SkyHubTheme.ACCENT_CYAN));
        for (FeatureCategory cat : FeatureCategory.values()) {
            int c = typeCounts.getOrDefault(cat, 0);
            if (c > 0 || cat == filterType) {
                typeItems.add(new DropdownItem(null, cat, null, cat.displayName(), c, cat.accentColor()));
            }
        }
        typeDropdownItems = typeItems;

        visibilityDropdownItems = List.of(
            new DropdownItem(null, null, VisibilityFilter.ALL, VisibilityFilter.ALL.label(), visAllCount, VisibilityFilter.ALL.accentColor()),
            new DropdownItem(null, null, VisibilityFilter.ACTIVE, VisibilityFilter.ACTIVE.label(), visActiveCount, VisibilityFilter.ACTIVE.accentColor()),
            new DropdownItem(null, null, VisibilityFilter.DISABLED, VisibilityFilter.DISABLED.label(), visDisabledCount, VisibilityFilter.DISABLED.accentColor())
        );

        previews.clear();
        filtered.sort(Comparator.comparing((HudWidget w) -> !cfg.isModFavorite(w.modId()))
            .thenComparingInt(w -> ModCatalog.sortPriority(w.modId()))
            .thenComparing(HudWidget::modName)
            .thenComparing(HudWidget::name, String.CASE_INSENSITIVE_ORDER));
        visibleWidgets = filtered;
        modulesByHudId = SkyHubRegistry.modulesByHudId();
        widgetIndex = null;
        filterWidgetList();

        computeToolbarLayout();
    }

    private void selectWidget(HudWidget widget) {
        selectedWidget = widget;
        searching = false;
        revealWidget(widget);
    }

    private void revealWidget(HudWidget widget) {
        int y = widgetMatches.indexOf(widget) * ROW;
        listScroll = Math.max(y + ROW - listHeight(), Math.min(listScroll, y));
    }

    private int listHeight() {
        return height - FOOTER - LIST_TOP;
    }

    private void filterWidgetList() {
        if (linkedModule != null) {
            Set<String> allowedIds = new LinkedHashSet<>();
            for (HudWidget w : linkedModule.hudWidgets()) {
                allowedIds.add(w.id());
            }
            widgetMatches = visibleWidgets.stream().filter(w -> allowedIds.contains(w.id())).toList();
        } else if (linkedWidget != null) {
            widgetMatches = visibleWidgets.contains(linkedWidget) ? List.of(linkedWidget) : List.of();
        } else {
            if (widgetQuery.isBlank()) {
                widgetMatches = visibleWidgets;
            } else {
                if (widgetIndex == null) {
                    widgetIndex = new HudSearchIndex(visibleWidgets);
                }
                widgetMatches = widgetIndex.search(
                    new FuzzySearchIndex.FilterOptions(widgetQuery, null, null, SkyHubConfig.get().favoriteMods()),
                    HudSearchIndex.Surface.EDITOR
                );
            }
        }
        listScroll = 0;
        if (selectedWidget != null) {
            if (widgetMatches.contains(selectedWidget)) revealWidget(selectedWidget);
            else selectedWidget = widgetMatches.isEmpty() ? null : widgetMatches.getFirst();
        }
    }

    private void renderLibrary(GuiGraphicsExtractor g, int mx, int my) {
        g.fill(0, TOOLBAR_H, sidebar, height - FOOTER, SkyHubTheme.SIDEBAR_BG);
        g.verticalLine(sidebar, TOOLBAR_H, height - FOOTER, SkyHubTheme.BORDER_SUBTLE);
        SkyHubTheme.drawBox(g, 6, TOOLBAR_H + 6, sidebar - 12, 20, SkyHubTheme.INPUT_BG,
            searching ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_SUBTLE);
        String count = widgetQuery.isEmpty() ? String.valueOf(widgetMatches.size()) : "x";
        String query = widgetQuery.isEmpty() ? "Find HUD..." : widgetQuery + (searching ? "_" : "");
        g.text(font, SkyHubTheme.truncate(font, query, sidebar - 32 - font.width(count)), 12, TOOLBAR_H + 12, SkyHubTheme.TEXT_SECONDARY, false);
        g.text(font, count, sidebar - 12 - font.width(count), TOOLBAR_H + 12, SkyHubTheme.ACCENT_CYAN, false);
        g.enableScissor(0, LIST_TOP, sidebar, height - FOOTER);
        if (widgetMatches.isEmpty()) g.centeredText(font, "No matches", sidebar / 2, LIST_TOP + 10, SkyHubTheme.TEXT_MUTED);
        for (int i = listScroll / ROW; i < widgetMatches.size(); i++) {
            int y = LIST_TOP + i * ROW - listScroll;
            if (y >= height - FOOTER) break;
            HudWidget w = widgetMatches.get(i);
            boolean hover = mx < sidebar && my >= Math.max(y, LIST_TOP) && my < y + ROW && openDropdown == OpenDropdown.NONE;
            if (hover || w == selectedWidget) {
                g.fill(4, y, sidebar - 5, y + ROW - 1, w == selectedWidget ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_HOVER);
            }
            ConfigModule rowModule = linkedModuleFor(w);
            boolean showCfgBtn = hover && rowModule != null && sidebar >= 120 && draggingWidget == null;
            int textMaxW = showCfgBtn ? (sidebar - 42) : (sidebar - 22);
            if (hover && !showCfgBtn && font.width(w.name()) > textMaxW && draggingWidget == null) {
                g.setComponentTooltipForNextFrame(font, List.of(Component.literal(w.name())), mx, my);
            }
            g.fill(7, y + 5, 9, y + ROW - 5, ModCatalog.accentColor(w.modId()));
            g.text(font, SkyHubTheme.truncate(font, w.name(), textMaxW), 14, y + 3, SkyHubTheme.TEXT_PRIMARY, false);
            String detail = w.modName() + (w.isEnabled() ? "" : "  ·  Off");
            g.text(font, SkyHubTheme.truncate(font, detail, textMaxW), 14, y + 14, SkyHubTheme.TEXT_MUTED, false);
            if (showCfgBtn) {
                int cfgW = 16;
                int cfgH = 16;
                int cfgX = sidebar - 8 - cfgW;
                int cfgY = y + (ROW - cfgH) / 2;
                boolean cfgHov = mx >= cfgX && mx <= cfgX + cfgW && my >= cfgY && my <= cfgY + cfgH;
                SkyHubTheme.drawBox(g, cfgX, cfgY, cfgW, cfgH,
                    cfgHov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.PANEL_BG,
                    cfgHov ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_SUBTLE);
                SkyHubTheme.drawSettingsIcon(g, cfgX + cfgW / 2, cfgY + cfgH / 2,
                    cfgHov ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.ACCENT_CYAN);
                if (cfgHov) {
                    g.setTooltipForNextFrame(font, Component.literal("Open module config: " + rowModule.title()), mx, my);
                }
            }
        }
        g.disableScissor();
        SkyHubTheme.drawScrollThumb(g, sidebar - 3, LIST_TOP, listHeight(), widgetMatches.size() * ROW, listScroll);
    }

    private void computeToolbarLayout() {
        backBtnX = 5;
        backBtnW = width < 390 ? 30 : 44;
        doneBtnW = 36;
        doneBtnX = width - 5 - doneBtnW;
        helpBtnSize = 20;
        helpBtnX = doneBtnX - 4 - helpBtnSize;
        modDropX = backBtnX + backBtnW + 4;
        sidebar = expanded ? 0 : Math.clamp(width / 4, 108, 222);
        view = HudViewport.fit(width, height, sidebar, TOOLBAR_H, FOOTER);
        int available = helpBtnX - modDropX - 16;
        visDropW = Math.min(80, available / 4);
        modDropW = typeDropW = Math.min(134, (available - visDropW - 48) / 2);
        typeDropX = modDropX + modDropW + 4;
        visDropX = typeDropX + typeDropW + 4;
    }

    private void showToast(String msg) {
        this.toast = msg;
        this.toastUntil = System.currentTimeMillis() + 2400L;
    }

    private List<DropdownItem> activeDropdownItems() {
        return switch (openDropdown) {
            case MOD -> modDropdownItems;
            case TYPE -> typeDropdownItems;
            case VISIBILITY -> visibilityDropdownItems;
            case NONE -> List.of();
        };
    }

    private int activeDropdownX() {
        return switch (openDropdown) {
            case MOD -> modDropX;
            case TYPE -> typeDropX;
            case VISIBILITY -> visDropX;
            case NONE -> 0;
        };
    }

    private int activeDropdownW() {
        int base = switch (openDropdown) {
            case MOD -> modDropW;
            case TYPE -> typeDropW;
            case VISIBILITY -> visDropW;
            case NONE -> 120;
        };
        return Math.max(openDropdown == OpenDropdown.VISIBILITY ? 124 : 152, base);
    }

    private int dropdownTop() {
        return TOOLBAR_H + 2;
    }

    private int activeDropdownHeight() {
        int rows = Math.min(Math.min(DROPDOWN_MAX_VISIBLE, (height - dropdownTop() - 10) / DROPDOWN_ROW_H), activeDropdownItems().size());
        return Math.max(DROPDOWN_ROW_H, rows * DROPDOWN_ROW_H + 6);
    }

    private void clampDropdownScroll() {
        int totalH = activeDropdownItems().size() * DROPDOWN_ROW_H;
        int viewH = activeDropdownHeight() - 6;
        int max = Math.max(0, totalH - viewH);
        dropdownScroll = Math.max(0, Math.min(max, dropdownScroll));
    }

    private boolean isHelpHovered(int mouseX, int mouseY) {
        return mouseX >= helpBtnX && mouseX <= helpBtnX + helpBtnSize
            && mouseY >= 5 && mouseY <= 5 + helpBtnSize;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, 0x7A070A10);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        computeToolbarLayout();
        extractBackground(g, mouseX, mouseY, partialTick);

        g.fill(0, 0, width, height, 0xAD070E1C);
        if (!expanded) renderLibrary(g, mouseX, mouseY);
        int cx = (int) view.x(mouseX);
        int cy = (int) view.y(mouseY);
        g.enableScissor(view.left() - 5, view.top() - 5, view.left() + Math.round(width * view.scale()) + 5,
            view.top() + Math.round(height * view.scale()) + 5);
        g.pose().pushMatrix();
        g.pose().translate(view.left(), view.top()).scale(view.scale());
        SkyHubTheme.drawBox(g, -1, -1, width + 2, height + 2, 0x70071324, SkyHubTheme.BORDER_SUBTLE);
        for (int x = width / 2 % 20; x < width; x += 20) {
            for (int y = height / 2 % 20; y < height; y += 20) g.fill(x, y, x + 2, y + 2, 0x38416286);
        }
        g.verticalLine(width / 2, 0, height, 0x4455809E);
        g.horizontalLine(0, width, height / 2, 0x4455809E);
        previews.clear();
        HudPreviewLayout layout = new HudPreviewLayout();
        if (selectedWidget != null) layout.reserve(bounds(selectedWidget));
        for (HudWidget w : widgetMatches) {
            if (w == selectedWidget || (!w.isEnabled() && visibilityFilter == VisibilityFilter.ALL && widgetQuery.isBlank())) continue;
            var box = bounds(w);
            if ((widgetMatches.size() == 1 || (box.width() <= width / 2 && box.height() <= height / 2)) && layout.reserve(box)) previews.add(w);
        }
        HudWidget hover = openDropdown == OpenDropdown.NONE ? findWidgetAt(cx, cy) : null;
        for (HudWidget w : previews) renderWidgetBox(g, w, false, w == hover, cx, cy);
        if (selectedWidget != null) {
            g.fill(0, 0, width, height, 0x7507101D);
            renderWidgetBox(g, selectedWidget, true, selectedWidget == hover, cx, cy);
        }
        for (var guide : activeGuides) {
            int color = guide.isCenterGuide() ? SkyHubTheme.GUIDE_CENTER : SkyHubTheme.GUIDE_EDGE;
            if (guide.vertical()) g.verticalLine(guide.position(), 0, height, color);
            else g.horizontalLine(0, width, guide.position(), color);
        }
        g.pose().popMatrix();
        g.disableScissor();
        g.fill(0, height - FOOTER, width, height, SkyHubTheme.PANEL_BG);
        if (selectedWidget == null) {
            String hint = widgetMatches.isEmpty() ? "Clear the search or change filters"
                : expanded ? "Drag a preview or type to find a HUD" : "Drag a HUD from the list or move a preview";
            g.centeredText(font, hint, width / 2, height - 24, SkyHubTheme.TEXT_SECONDARY);
        }

        // Top floating toolbar
        renderToolbar(g, mouseX, mouseY);

        if (selectedWidget != null) {
            renderSelectedInspector(g, selectedWidget, mouseX, mouseY);
        }

        if (System.currentTimeMillis() < toastUntil && !toast.isBlank()) {
            int tw = font.width(toast) + 18;
            SkyHubTheme.drawBox(g, (width - tw) / 2, TOOLBAR_H + 8, tw, 18, 0xEE101824, SkyHubTheme.ACCENT_GREEN);
            g.centeredText(font, toast, width / 2, TOOLBAR_H + 13, SkyHubTheme.ACCENT_GREEN);
        }

        // Render open dropdown OR hoverable Help popover on top of everything
        if (openDropdown != OpenDropdown.NONE) {
            renderDropdownMenu(g, mouseX, mouseY);
        } else if (isHelpHovered(mouseX, mouseY)) {
            renderHelpPopover(g);
        }
    }

    private void renderWidgetBox(GuiGraphicsExtractor g, HudWidget w, boolean selected, boolean hovered, int mouseX, int mouseY) {
        int x = clampX(w.getX(), w.getScaledWidth());
        int y = clampY(w.getY(), w.getScaledHeight());
        int bw = w.getScaledWidth();
        int bh = w.getScaledHeight();

        boolean enabled = w.isEnabled();
        int accent = ModCatalog.accentColor(w.modId());
        boolean focused = selected || hovered;
        boolean oversized = bw > width / 2 && bh > height / 2;
        int fill = oversized ? 0x150D1B2D : focused ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.SIDEBAR_BG;
        int border = selected ? SkyHubTheme.ACCENT_AMBER : hovered ? SkyHubTheme.ACCENT_CYAN
            : enabled ? SkyHubTheme.BORDER_SUBTLE : SkyHubTheme.BORDER_MUTED;
        SkyHubTheme.drawBox(g, x, y, bw, bh, fill, border);
        if (bw > 4 && bh > 4) g.fill(x + 1, y + 1, x + 3, y + bh - 1, enabled ? accent : SkyHubTheme.TEXT_MUTED);
        if (selected && w.canScale()) {
            HudSnapEngine.ResizeCorner hoveredCorner = openDropdown == OpenDropdown.NONE
                ? hitTestCornerHandle(w, mouseX, mouseY)
                : null;
            drawCornerHandle(g, x, y, accent, hoveredCorner == HudSnapEngine.ResizeCorner.NW || resizeCorner == HudSnapEngine.ResizeCorner.NW);
            drawCornerHandle(g, x + bw, y, accent, hoveredCorner == HudSnapEngine.ResizeCorner.NE || resizeCorner == HudSnapEngine.ResizeCorner.NE);
            drawCornerHandle(g, x, y + bh, accent, hoveredCorner == HudSnapEngine.ResizeCorner.SW || resizeCorner == HudSnapEngine.ResizeCorner.SW);
            drawCornerHandle(g, x + bw, y + bh, accent, hoveredCorner == HudSnapEngine.ResizeCorner.SE || resizeCorner == HudSnapEngine.ResizeCorner.SE);
        }

        if (bh >= 11 && bw > 16 && !oversized) {
            String label = w.name().replace(" — Position", "");
            int color = focused || enabled ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_MUTED;
            g.text(font, SkyHubTheme.truncate(font, label, bw - 10), x + 6, y + (bh - 8) / 2, color, false);
        }
    }

    private void renderToolbar(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        g.fill(0, 0, width, TOOLBAR_H, SkyHubTheme.SIDEBAR_BG);
        g.horizontalLine(0, width, TOOLBAR_H, SkyHubTheme.BORDER_SUBTLE);

        int py = 5;
        boolean backHovered = mouseY <= TOOLBAR_H && mouseX >= backBtnX && mouseX <= backBtnX + backBtnW;
        boolean doneHovered = mouseY <= TOOLBAR_H && mouseX >= doneBtnX && mouseX <= doneBtnX + doneBtnW;
        SkyHubTheme.drawPill(g, font, backBtnX, py, backBtnW, 20, width < 390 ? "Hub" : "\u2190 Hub",
            backHovered ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_BG, backHovered ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.TEXT_PRIMARY);

        // Mod Dropdown
        String modLabel = filterModId == null ? (modDropW < 66 ? "Mods" : "All mods") : resolveModName(filterModId);
        int modAccent = filterModId == null ? SkyHubTheme.ACCENT_CYAN : ModCatalog.accentColor(filterModId);
        boolean modActive = filterModId != null || openDropdown == OpenDropdown.MOD;
        renderDropdownButton(g, modDropX, py, modDropW, 20, modLabel, modAccent, modActive, openDropdown == OpenDropdown.MOD);

        // Type Dropdown
        String typeLabel = filterType == null ? (typeDropW < 69 ? "Types" : "All types") : filterType.displayName();
        int typeAccent = filterType == null ? SkyHubTheme.ACCENT_CYAN : filterType.accentColor();
        boolean typeActive = filterType != null || openDropdown == OpenDropdown.TYPE;
        renderDropdownButton(g, typeDropX, py, typeDropW, 20, typeLabel, typeAccent, typeActive, openDropdown == OpenDropdown.TYPE);

        // Visibility Dropdown (All HUDs / Active / Hidden)
        boolean visActive = visibilityFilter != VisibilityFilter.ALL || openDropdown == OpenDropdown.VISIBILITY;
        renderDropdownButton(g, visDropX, py, visDropW, 20,
            visDropW < 65 && visibilityFilter == VisibilityFilter.ALL ? "All" : visibilityFilter.label(),
            visibilityFilter.accentColor(), visActive, openDropdown == OpenDropdown.VISIBILITY);

        int listX = visDropX + visDropW + 4;
        SkyHubTheme.drawPill(g, font, listX, py, Math.min(86, helpBtnX - listX - 4), 20,
            width < 470 ? (expanded ? "List" : "Expand") : (expanded ? "Show list" : "Hide list"),
            SkyHubTheme.CARD_SELECTED, SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.ACCENT_CYAN);

        // Square Help (?) Button
        boolean helpHov = isHelpHovered(mouseX, mouseY);
        SkyHubTheme.drawPill(g, font, helpBtnX, py, helpBtnSize, helpBtnSize, "?",
            helpHov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_BG,
            helpHov ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_SUBTLE,
            helpHov ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.TEXT_SECONDARY);

        // Done Button
        SkyHubTheme.drawPill(g, font, doneBtnX, py, doneBtnW, 20, "Done",
            doneHovered ? SkyHubTheme.ACCENT_GREEN : SkyHubTheme.ACCENT_GREEN_BG, SkyHubTheme.ACCENT_GREEN,
            doneHovered ? SkyHubTheme.SIDEBAR_BG : SkyHubTheme.ACCENT_GREEN);
    }

    private void renderHelpPopover(GuiGraphicsExtractor g) {
        int keyColW = 120;
        int descColW = 128;
        int pad = 10;
        int popW = pad * 2 + keyColW + descColW;
        int headerH = 20;
        int rowH = 14;
        int popH = headerH + HELP_ROWS.length * rowH + 8;

        int px = Math.max(8, Math.min(width - popW - 8, helpBtnX + helpBtnSize - popW));
        int py = TOOLBAR_H + 4;

        SkyHubTheme.drawBox(g, px, py, popW, popH, SkyHubTheme.PANEL_BG, SkyHubTheme.ACCENT_CYAN);
        g.text(font, "HUD Canvas Controls", px + pad, py + 6, SkyHubTheme.TEXT_PRIMARY, true);
        g.horizontalLine(px + 6, px + popW - 6, py + headerH - 1, SkyHubTheme.BORDER_SUBTLE);

        int y = py + headerH + 4;
        for (String[] row : HELP_ROWS) {
            g.text(font, row[0], px + pad, y, SkyHubTheme.ACCENT_CYAN, false);
            g.text(font, row[1], px + pad + keyColW, y, SkyHubTheme.TEXT_SECONDARY, false);
            y += rowH;
        }
    }

    private void renderDropdownButton(
        GuiGraphicsExtractor g,
        int x,
        int y,
        int w,
        int h,
        String label,
        int accent,
        boolean active,
        boolean open
    ) {
        int bg = open ? SkyHubTheme.CARD_SELECTED
            : (active ? SkyHubTheme.withAlpha(accent, 0x33) : SkyHubTheme.CARD_BG);
        int border = (open || active) ? accent : SkyHubTheme.BORDER_SUBTLE;
        SkyHubTheme.drawBox(g, x, y, w, h, bg, border);

        String trimmed = SkyHubTheme.truncate(font, label, Math.max(24, w - 20));
        g.text(font, trimmed, x + 6, y + 6, active ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_SECONDARY, false);
        SkyHubTheme.drawChevron(g, x + w - 12, y + 7, true, active ? accent : SkyHubTheme.TEXT_MUTED);
    }

    private void renderDropdownMenu(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<DropdownItem> items = activeDropdownItems();
        int dx = Math.min(activeDropdownX(), Math.max(8, width - activeDropdownW() - 8));
        int dy = dropdownTop();
        int dw = activeDropdownW();
        int dh = activeDropdownHeight();

        SkyHubTheme.drawBox(g, dx, dy, dw, dh, SkyHubTheme.PANEL_BG, SkyHubTheme.BORDER_ACTIVE);
        if (items.isEmpty()) g.text(font, "No matches", dx + 6, dy + 6, SkyHubTheme.TEXT_MUTED, false);
        g.enableScissor(dx + 1, dy + 3, dx + dw - 1, dy + dh - 3);

        int y = dy + 3 - (int) dropdownScroll;
        for (DropdownItem item : items) {
            if (y + DROPDOWN_ROW_H >= dy && y <= dy + dh) {
                boolean selected = isDropdownItemSelected(item);
                boolean hovered = mouseX >= dx + 2 && mouseX <= dx + dw - 2
                    && mouseY >= y && mouseY < y + DROPDOWN_ROW_H
                    && mouseY >= dy + 2 && mouseY <= dy + dh - 2;

                if (selected || hovered) {
                    g.fill(dx + 2, y, dx + dw - 2, y + DROPDOWN_ROW_H,
                        selected ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_HOVER);
                }

                g.fill(dx + 6, y + 5, dx + 9, y + DROPDOWN_ROW_H - 5, item.accentColor());

                String cnt = String.valueOf(item.count());
                int cntW = font.width(cnt);
                g.text(font, cnt, dx + dw - 8 - cntW, y + 6, SkyHubTheme.TEXT_MUTED, false);

                int maxLabelW = Math.max(30, dw - 24 - cntW);
                g.text(font, SkyHubTheme.truncate(font, item.label(), maxLabelW),
                    dx + 14, y + 6,
                    selected ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.TEXT_SECONDARY, false);
            }
            y += DROPDOWN_ROW_H;
        }

        g.disableScissor();
        SkyHubTheme.drawScrollThumb(g, dx + dw - 4, dy + 3, dh - 6, items.size() * DROPDOWN_ROW_H, dropdownScroll);
    }

    private boolean isDropdownItemSelected(DropdownItem item) {
        return switch (openDropdown) {
            case MOD -> (item.modId() == null && filterModId == null)
                || (item.modId() != null && item.modId().equals(filterModId));
            case TYPE -> item.category() == filterType;
            case VISIBILITY -> item.visibility() == visibilityFilter;
            case NONE -> false;
        };
    }

    private String resolveModName(String modId) {
        for (DropdownItem item : modDropdownItems) {
            if (modId.equals(item.modId())) return item.label();
        }
        return ModCatalog.shortLabel(modId, modId);
    }

    private void renderSelectedInspector(GuiGraphicsExtractor g, HudWidget w, int mouseX, int mouseY) {
        int barW = Math.min(620, width - 20);
        int barH = 28;
        int bx = (width - barW) / 2;
        int by = inspectorY();

        SkyHubTheme.drawBox(g, bx, by, barW, barH, SkyHubTheme.PANEL_BG, ModCatalog.accentColor(w.modId()));

        String info = w.modName() + "  /  " + w.name() + (w.isEnabled() ? "" : "  ·  Off");
        String position = String.format(Locale.ROOT, "X %d   Y %d    %.2fx", w.getX(), w.getY(), w.getScale());
        int right = bx + barW - 6;

        ConfigModule linkedMod = linkedModuleFor(w);
        if (linkedMod != null) {
            int cw = 20;
            int cx = right - cw;
            boolean cHov = openDropdown == OpenDropdown.NONE
                && mouseX >= cx && mouseX <= cx + cw && mouseY >= by + 4 && mouseY <= by + 24;
            SkyHubTheme.drawBox(g, cx, by + 4, cw, 20,
                cHov ? SkyHubTheme.CARD_SELECTED : SkyHubTheme.CARD_BG,
                cHov ? SkyHubTheme.ACCENT_CYAN : SkyHubTheme.BORDER_ACTIVE);
            SkyHubTheme.drawSettingsIcon(g, cx + cw / 2, by + 14,
                cHov ? SkyHubTheme.TEXT_PRIMARY : SkyHubTheme.ACCENT_CYAN);
            if (cHov) {
                g.setTooltipForNextFrame(font, Component.literal("Open module config: " + linkedMod.title()), mouseX, mouseY);
            }
            right -= (cw + 4);
        }

        if (w.canReset()) {
            int rw = 42;
            SkyHubTheme.drawPill(g, font, right - rw, by + 4, rw, 20, "Reset",
                SkyHubTheme.CARD_BG, SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.ACCENT_AMBER);
            right -= (rw + 4);
        }
        if (w.canToggle()) {
            int tw = 44;
            boolean on = w.isEnabled();
            SkyHubTheme.drawPill(g, font, right - tw, by + 4, tw, 20, on ? "ON" : "OFF",
                on ? SkyHubTheme.ACCENT_GREEN_BG : SkyHubTheme.CARD_BG,
                on ? SkyHubTheme.ACCENT_GREEN : SkyHubTheme.BORDER_SUBTLE,
                on ? SkyHubTheme.ACCENT_GREEN : SkyHubTheme.TEXT_MUTED);
            right -= (tw + 4);
        }
        if (w.canScale()) {
            SkyHubTheme.drawPill(g, font, right - 18, by + 4, 18, 20, "+",
                SkyHubTheme.CARD_BG, SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.TEXT_PRIMARY);
            right -= 21;
            SkyHubTheme.drawPill(g, font, right - 18, by + 4, 18, 20, "-",
                SkyHubTheme.CARD_BG, SkyHubTheme.BORDER_SUBTLE, SkyHubTheme.TEXT_PRIMARY);
            right -= 22;
        }

        g.text(font, SkyHubTheme.truncate(font, info, Math.max(60, right - bx - 12)),
            bx + 8, by + 4, SkyHubTheme.TEXT_PRIMARY, false);
        g.text(font, SkyHubTheme.truncate(font, position, right - bx - 12),
            bx + 8, by + 16, SkyHubTheme.TEXT_SECONDARY, false);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
        double mx = event.x();
        double my = event.y();
        int button = event.button();

        // 0. Open dropdown click / dismiss
        if (openDropdown != OpenDropdown.NONE) {
            int dx = Math.min(activeDropdownX(), Math.max(8, width - activeDropdownW() - 8));
            int dy = dropdownTop();
            int dw = activeDropdownW();
            int dh = activeDropdownHeight();
            if (mx >= dx && mx <= dx + dw && my >= dy && my <= dy + dh) {
                int y = dy + 3 - (int) dropdownScroll;
                for (DropdownItem item : activeDropdownItems()) {
                    if (my >= y && my < y + DROPDOWN_ROW_H) {
                        if (linkedWidget != null || linkedModule != null) {
                            linkedWidget = null;
                            linkedModule = null;
                            widgetQuery = "";
                            selectedWidget = null;
                        }
                        if (openDropdown == OpenDropdown.MOD) {
                            filterModId = item.modId();
                        } else if (openDropdown == OpenDropdown.TYPE) {
                            filterType = item.category();
                        } else if (openDropdown == OpenDropdown.VISIBILITY && item.visibility() != null) {
                            visibilityFilter = item.visibility();
                        }
                        openDropdown = OpenDropdown.NONE;
                        dropdownScroll = 0;
                        rebuildVisibleWidgets();
                        return true;
                    }
                    y += DROPDOWN_ROW_H;
                }
                return true;
            }
            if (my > TOOLBAR_H) {
                openDropdown = OpenDropdown.NONE;
                dropdownScroll = 0;
                return true;
            }
        }

        // 1. Toolbar clicks
        if (my <= TOOLBAR_H) {
            if (mx >= backBtnX && mx <= backBtnX + backBtnW) {
                openDropdown = OpenDropdown.NONE;
                saveAllDirty();
                minecraft.gui.setScreen(returnScreen instanceof SkyHubScreen ? returnScreen : new SkyHubScreen(returnScreen));
                return true;
            }
            int listX = visDropX + visDropW + 4;
            if (mx >= listX && mx < Math.min(listX + 86, helpBtnX - 4)) {
                expanded = !expanded;
                computeToolbarLayout();
                openDropdown = OpenDropdown.NONE;
                return true;
            }
            if (mx >= modDropX && mx <= modDropX + modDropW) {
                openDropdown = (openDropdown == OpenDropdown.MOD) ? OpenDropdown.NONE : OpenDropdown.MOD;
                dropdownScroll = 0;
                return true;
            }
            if (mx >= typeDropX && mx <= typeDropX + typeDropW) {
                openDropdown = (openDropdown == OpenDropdown.TYPE) ? OpenDropdown.NONE : OpenDropdown.TYPE;
                dropdownScroll = 0;
                return true;
            }
            if (mx >= visDropX && mx <= visDropX + visDropW) {
                openDropdown = (openDropdown == OpenDropdown.VISIBILITY) ? OpenDropdown.NONE : OpenDropdown.VISIBILITY;
                dropdownScroll = 0;
                return true;
            }
            openDropdown = OpenDropdown.NONE;
            if (mx >= doneBtnX && mx <= doneBtnX + doneBtnW) {
                onClose();
                return true;
            }
            return true;
        }

        searching = false;
        if (mx < sidebar && my < height - FOOTER) {
            if (my < LIST_TOP) {
                searching = true;
                if (mx >= sidebar - 24) {
                    linkedWidget = null;
                    linkedModule = null;
                    widgetQuery = "";
                    filterWidgetList();
                }
            } else {
                int index = ((int) my - LIST_TOP + listScroll) / ROW;
                if (index >= 0 && index < widgetMatches.size()) {
                    HudWidget clickedWidget = widgetMatches.get(index);
                    ConfigModule rowModule = linkedModuleFor(clickedWidget);
                    int rowY = LIST_TOP + index * ROW - listScroll;
                    if (button == InputConstants.MOUSE_BUTTON_LEFT && rowModule != null && sidebar >= 120) {
                        int cfgW = 16;
                        int cfgH = 16;
                        int cfgX = sidebar - 8 - cfgW;
                        int cfgY = rowY + (ROW - cfgH) / 2;
                        if (mx >= cfgX && mx <= cfgX + cfgW && my >= cfgY && my <= cfgY + cfgH) {
                            openModuleConfig(rowModule);
                            return true;
                        }
                    }
                    selectWidget(clickedWidget);
                    if (button == InputConstants.MOUSE_BUTTON_LEFT) {
                        draggingWidget = selectedWidget;
                        dragFromList = true;
                        dragOffsetX = selectedWidget.getScaledWidth() / 2;
                        dragOffsetY = selectedWidget.getScaledHeight() / 2;
                    }
                }
            }
            return true;
        }
        if (overInspector(mx, my)) {
            int barW = Math.min(620, width - 20);
            int bx = (width - barW) / 2;
            int right = bx + barW - 6;
            ConfigModule linkedMod = linkedModuleFor(selectedWidget);
            if (linkedMod != null) {
                int cw = 20;
                if (mx >= right - cw && mx <= right) {
                    openModuleConfig(linkedMod);
                    return true;
                }
                right -= (cw + 4);
            }
            if (selectedWidget.canReset()) {
                int rw = 42;
                if (mx >= right - rw && mx <= right) {
                    selectedWidget.reset();
                    showToast("Reset " + selectedWidget.name());
                    return true;
                }
                right -= (rw + 4);
            }
            if (selectedWidget.canToggle()) {
                int tw = 44;
                if (mx >= right - tw && mx <= right) {
                    selectedWidget.setEnabled(!selectedWidget.isEnabled());
                    rebuildVisibleWidgets();
                    return true;
                }
                right -= (tw + 4);
            }
            if (selectedWidget.canScale()) {
                if (mx >= right - 18 && mx <= right) {
                    selectedWidget.setScale(selectedWidget.getScale() + 0.1);
                    return true;
                }
                right -= 21;
                if (mx >= right - 18 && mx <= right) {
                    selectedWidget.setScale(selectedWidget.getScale() - 0.1);
                    return true;
                }
            }
            return true;
        }

        if (my >= height - FOOTER) return true;
        mx = view.x(mx);
        my = view.y(my);
        // 3. Corner resize handles FIRST (before body drag)
        if (button == InputConstants.MOUSE_BUTTON_LEFT && selectedWidget != null && selectedWidget.canScale()) {
            HudSnapEngine.ResizeCorner corner = hitTestCornerHandle(selectedWidget, mx, my);
            if (corner != null) {
                int wx = clampX(selectedWidget.getX(), selectedWidget.getScaledWidth());
                int wy = clampY(selectedWidget.getY(), selectedWidget.getScaledHeight());
                int ww = selectedWidget.getScaledWidth();
                int wh = selectedWidget.getScaledHeight();

                resizingWidget = selectedWidget;
                resizeCorner = corner;
                resizeAnchorX = (corner == HudSnapEngine.ResizeCorner.SE || corner == HudSnapEngine.ResizeCorner.NE)
                    ? wx : (wx + ww);
                resizeAnchorY = (corner == HudSnapEngine.ResizeCorner.SE || corner == HudSnapEngine.ResizeCorner.SW)
                    ? wy : (wy + wh);
                return true;
            }
        }

        // 4. Hit-test widgets
        HudWidget hit = findWidgetAt(mx, my);
        if (hit != null) {
            selectWidget(hit);
            if (button == InputConstants.MOUSE_BUTTON_RIGHT && hit.canToggle()) {
                hit.setEnabled(!hit.isEnabled());
                showToast(hit.name() + ": " + (hit.isEnabled() ? "ON" : "OFF"));
                rebuildVisibleWidgets();
                return true;
            }
            if (button == InputConstants.MOUSE_BUTTON_LEFT) {
                draggingWidget = hit;
                dragOffsetX = (int) mx - clampX(hit.getX(), hit.getScaledWidth());
                dragOffsetY = (int) my - clampY(hit.getY(), hit.getScaledHeight());
                return true;
            }
        } else {
            selectedWidget = null;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (resizingWidget != null && resizeCorner != null) {
            HudSnapEngine.ResizeResult res = HudSnapEngine.computeCornerResize(
                resizeCorner,
                resizeAnchorX,
                resizeAnchorY,
                view.x(event.x()),
                view.y(event.y()),
                resizingWidget.getWidth(),
                resizingWidget.getHeight(),
                0,
                width,
                height
            );
            resizingWidget.setScale(res.scale());
            resizingWidget.setPosition(res.x(), res.y());
            return true;
        }
        if (draggingWidget == null) return false;

        if (dragFromList) {
            if (event.x() < view.left() || view.y(event.y()) < 0 || view.y(event.y()) > height) return true;
            dragFromList = false;
        }
        int rawX = (int) Math.round(view.x(event.x())) - dragOffsetX;
        int rawY = (int) Math.round(view.y(event.y())) - dragOffsetY;

        boolean shiftHeld = (event.modifiers() & InputConstants.MOD_SHIFT) != 0;
        boolean doSnap = snapEnabled && !shiftHeld;

        List<HudSnapEngine.Box> others = new ArrayList<>(previews.size());
        for (HudWidget w : previews) {
            if (w == draggingWidget) continue;
            others.add(new HudSnapEngine.Box(
                w.id(),
                clampX(w.getX(), w.getScaledWidth()),
                clampY(w.getY(), w.getScaledHeight()),
                w.getScaledWidth(),
                w.getScaledHeight()
            ));
        }

        HudSnapEngine.Box moving = new HudSnapEngine.Box(
            draggingWidget.id(),
            rawX,
            rawY,
            draggingWidget.getScaledWidth(),
            draggingWidget.getScaledHeight()
        );
        HudSnapEngine.SnapResult snapped = HudSnapEngine.snap(moving, others, width, height, SNAP_THRESHOLD_PX, doSnap);
        draggingWidget.setPosition(snapped.x(), snapped.y());
        activeGuides = snapped.guides();
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (resizingWidget != null) {
            resizingWidget = null;
            resizeCorner = null;
            return true;
        }
        if (draggingWidget != null) {
            dragFromList = false;
            draggingWidget = null;
            activeGuides = List.of();
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (openDropdown == OpenDropdown.NONE && mouseX < sidebar) {
            listScroll = Math.clamp(Math.round(listScroll - scrollY * ROW), 0, Math.max(0, widgetMatches.size() * ROW - listHeight()));
            return true;
        }
        if (openDropdown != OpenDropdown.NONE) {
            int dx = Math.min(activeDropdownX(), Math.max(8, width - activeDropdownW() - 8));
            int dy = dropdownTop();
            int dw = activeDropdownW();
            int dh = activeDropdownHeight();
            if (mouseX >= dx && mouseX <= dx + dw && mouseY >= dy && mouseY <= dy + dh) {
                dropdownScroll -= scrollY * 20.0;
                clampDropdownScroll();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (openDropdown != OpenDropdown.NONE || draggingWidget != null || resizingWidget != null) return true;
        expanded = false;
        searching = true;
        computeToolbarLayout();
        if (linkedWidget != null || linkedModule != null) {
            linkedWidget = null;
            linkedModule = null;
            widgetQuery = "";
        }
        if (widgetQuery.length() < 60 && !Character.isISOControl(event.codepoint())) {
            widgetQuery += Character.toString(event.codepoint());
            filterWidgetList();
        }
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (openDropdown == OpenDropdown.NONE && (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER)) {
            int index = listScroll / ROW;
            if (index < widgetMatches.size()) selectWidget(widgetMatches.get(index));
            return true;
        }
        if (openDropdown == OpenDropdown.NONE && key == InputConstants.KEY_ESCAPE && linkedWidget == null && linkedModule == null && !widgetQuery.isEmpty()) {
            widgetQuery = "";
            filterWidgetList();
            searching = false;
            return true;
        }
        if (openDropdown == OpenDropdown.NONE && key == InputConstants.KEY_BACKSPACE) {
            if (!widgetQuery.isEmpty()) {
                linkedWidget = null;
                linkedModule = null;
                searching = true;
                widgetQuery = widgetQuery.substring(0, widgetQuery.offsetByCodePoints(widgetQuery.length(), -1));
                filterWidgetList();
            }
            return true;
        }
        if (key == InputConstants.KEY_ESCAPE && openDropdown != OpenDropdown.NONE) {
            openDropdown = OpenDropdown.NONE;
            dropdownScroll = 0;
            return true;
        }
        if (key == InputConstants.KEY_TAB) {
            openDropdown = OpenDropdown.NONE;
            saveAllDirty();
            minecraft.gui.setScreen(returnScreen instanceof SkyHubScreen ? returnScreen : new SkyHubScreen(returnScreen));
            return true;
        }
        if (openDropdown != OpenDropdown.NONE) return true;
        if (selectedWidget != null) {
            int step = (event.modifiers() & InputConstants.MOD_SHIFT) != 0 ? 5 : 1;
            int dx = 0, dy = 0;
            if (key == InputConstants.KEY_LEFT) dx = -step;
            else if (key == InputConstants.KEY_RIGHT) dx = step;
            else if (key == InputConstants.KEY_UP) dy = -step;
            else if (key == InputConstants.KEY_DOWN) dy = step;

            if (dx != 0 || dy != 0) {
                selectedWidget.setPosition(
                    clampX(selectedWidget.getX() + dx, selectedWidget.getScaledWidth()),
                    clampY(selectedWidget.getY() + dy, selectedWidget.getScaledHeight())
                );
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        saveAllDirty();
        minecraft.gui.setScreen(returnScreen);
    }

    private void saveAllDirty() {
        Set<String> savedMods = new LinkedHashSet<>();
        for (HudWidget w : SkyHubRegistry.INSTANCE.hudWidgets()) {
            if (w.isDirty()) {
                w.save();
                savedMods.add(w.modName());
            }
        }
        if (!savedMods.isEmpty()) {
            showToast("Saved HUD layout to " + String.join(", ", savedMods));
        }
    }

    private HudPreviewLayout.Bounds bounds(HudWidget w) {
        int bw = w.getScaledWidth();
        int bh = w.getScaledHeight();
        return new HudPreviewLayout.Bounds(clampX(w.getX(), bw), clampY(w.getY(), bh), bw, bh);
    }

    private int inspectorY() {
        return height - 33;
    }

    private boolean overInspector(double mx, double my) {
        int barW = Math.min(620, width - 20);
        return selectedWidget != null && my >= inspectorY() && my <= inspectorY() + 28
            && mx >= (width - barW) / 2 && mx <= (width + barW) / 2;
    }

    private HudWidget findWidgetAt(double mx, double my) {
        if (mx < 0 || my < 0 || mx >= width || my >= height) return null;
        if (selectedWidget != null && isOverWidget(selectedWidget, mx, my)) {
            return selectedWidget;
        }
        for (HudWidget w : previews) {
            if (isOverWidget(w, mx, my)) return w;
        }
        return null;
    }

    private void drawCornerHandle(GuiGraphicsExtractor g, int cx, int cy, int accent, boolean active) {
        int half = Math.round(3 / view.scale());
        int fill = active ? 0xFFFFFFFF : accent;
        int border = active ? accent : 0xFF0A0E15;
        SkyHubTheme.drawBox(g, cx - half, cy - half, half * 2, half * 2, fill, border);
    }

    private HudSnapEngine.ResizeCorner hitTestCornerHandle(HudWidget w, double mx, double my) {
        int x = clampX(w.getX(), w.getScaledWidth());
        int y = clampY(w.getY(), w.getScaledHeight());
        int bw = w.getScaledWidth();
        int bh = w.getScaledHeight();
        int r = Math.min(7, Math.round(4 / view.scale()));

        if (Math.abs(mx - x) <= r && Math.abs(my - y) <= r) return HudSnapEngine.ResizeCorner.NW;
        if (Math.abs(mx - (x + bw)) <= r && Math.abs(my - y) <= r) return HudSnapEngine.ResizeCorner.NE;
        if (Math.abs(mx - x) <= r && Math.abs(my - (y + bh)) <= r) return HudSnapEngine.ResizeCorner.SW;
        if (Math.abs(mx - (x + bw)) <= r && Math.abs(my - (y + bh)) <= r) return HudSnapEngine.ResizeCorner.SE;
        return null;
    }

    private boolean isOverWidget(HudWidget w, double mx, double my) {
        int x = clampX(w.getX(), w.getScaledWidth());
        int y = clampY(w.getY(), w.getScaledHeight());
        return mx >= x && mx <= x + w.getScaledWidth() && my >= y && my <= y + w.getScaledHeight();
    }

    private int clampX(int x, int w) {
        return Math.clamp(x, 0, Math.max(0, width - w));
    }

    private int clampY(int y, int h) {
        return Math.clamp(y, 0, Math.max(0, height - h));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
