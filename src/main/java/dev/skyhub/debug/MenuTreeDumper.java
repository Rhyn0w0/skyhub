package dev.skyhub.debug;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.skyhub.SkyHubClient;
import dev.skyhub.config.CustomMenuLayout;
import dev.skyhub.config.CustomMenuManager;
import dev.skyhub.config.SkyHubConfig;
import dev.skyhub.model.FeatureCategory;
import dev.skyhub.model.ModCatalog;
import dev.skyhub.model.ModEntry;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.registry.UnifiedRegistry;
import dev.skyhub.ui.SettingTreeBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Debug utility that dumps the full evaluated SkyHub config menu tree (By-Type layout,
 * per-mod native category trees, and organization diagnostics) to text and JSON files
 * for offline auditing and evaluation.
 */
public final class MenuTreeDumper {
    public static final String TEXT_FILE = "menu-tree.txt";
    public static final String JSON_FILE = "menu-tree.json";
    public static final String STARTER_MENU_FILE = "menu-starter.jsonc";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public record DumpResult(
        Path textFile,
        Path jsonFile,
        int totalMods,
        int totalSettings,
        int totalHuds,
        int totalOtherBucketSettings,
        int duplicateTitleGroups,
        int bareAmbiguousTitles
    ) {}

    private MenuTreeDumper() {}

    public static Path defaultOutputDir() {
        String override = System.getProperty("skyhub.dumpTreeDir");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return FabricLoader.getInstance().getConfigDir().resolve("skyhub").resolve("debug");
    }

    /**
     * Dumps the current live UnifiedRegistry state using the active SkyHubConfig layout.
     */
    public static DumpResult dumpLive(Path outputDir) throws IOException {
        UnifiedRegistry reg = UnifiedRegistry.getInstance();
        reg.ensureInitialized();
        SkyHubConfig cfg = SkyHubConfig.get();
        boolean onlySkyBlock = cfg.onlySkyBlockMods();

        CustomMenuManager.LoadedMenu activeCustom = cfg.hasCustomMenu()
            ? CustomMenuManager.getInstance().findByFileName(cfg.customMenuFile())
            : null;
        CustomMenuLayout layout = activeCustom != null
            ? activeCustom.layout()
            : CustomMenuManager.defaultLayout();
        String layoutName = activeCustom != null
            ? activeCustom.displayName() + " (" + activeCustom.fileName() + ")"
            : "Default (bundled)";

        List<ModEntry> scopedMods = new ArrayList<>();
        for (ModEntry m : reg.mods()) {
            if (onlySkyBlock && !m.isSkyBlockMod()) continue;
            scopedMods.add(m);
        }
        List<SettingEntry> scopedSettings = new ArrayList<>();
        for (SettingEntry s : reg.settings()) {
            if (onlySkyBlock && !ModCatalog.isSkyBlockMod(s.modId())) continue;
            scopedSettings.add(s);
        }

        return dumpTo(outputDir, layoutName, layout, scopedMods, scopedSettings, reg.hudWidgets().size());
    }

    /**
     * Pure/testable entrypoint that evaluates the given layout and writes both
     * {@code menu-tree.txt} and {@code menu-tree.json} to {@code outputDir}.
     */
    public static DumpResult dumpTo(
        Path outputDir,
        String layoutName,
        CustomMenuLayout layout,
        List<ModEntry> mods,
        List<SettingEntry> settings,
        int hudWidgetCount
    ) throws IOException {
        Files.createDirectories(outputDir);

        CustomMenuManager.EvaluationResult eval = CustomMenuManager.evaluateFull(layout, settings, mods);
        List<CustomMenuManager.EvaluatedSection> evaluated = eval.sections();

        // Compute diagnostics across all By-Type sections
        int totalOther = 0;
        List<Map<String, Object>> sectionSummaries = new ArrayList<>();
        List<String> duplicateFindings = new ArrayList<>();
        List<String> ambiguousFindings = new ArrayList<>();

        for (CustomMenuManager.EvaluatedSection sec : evaluated) {
            int otherCount = 0;
            for (SettingTreeBuilder.SectionNode root : sec.roots()) {
                if ("Other".equalsIgnoreCase(root.title())) {
                    otherCount += root.totalSettings();
                }
            }
            totalOther += otherCount;

            Map<String, Object> secSum = new LinkedHashMap<>();
            secSum.put("id", sec.id());
            secSum.put("title", sec.title());
            secSum.put("totalSettings", sec.entries().size());
            secSum.put("subsections", sec.roots().size());
            secSum.put("otherBucketSettings", otherCount);
            sectionSummaries.add(secSum);

            collectSectionDiagnostics(sec.title(), sec.roots(), duplicateFindings, ambiguousFindings);
        }

        // Build text report
        String text = buildTextReport(
            layoutName, mods, settings, hudWidgetCount, evaluated,
            sectionSummaries, totalOther, duplicateFindings, ambiguousFindings
        );

        // Build structured JSON report
        Map<String, Object> jsonRoot = buildJsonReport(
            layoutName, mods, settings, hudWidgetCount, evaluated,
            sectionSummaries, totalOther, duplicateFindings, ambiguousFindings
        );

        Path textPath = outputDir.resolve(TEXT_FILE);
        Path jsonPath = outputDir.resolve(JSON_FILE);
        Path starterPath = outputDir.resolve(STARTER_MENU_FILE);
        Files.writeString(textPath, text, StandardCharsets.UTF_8);
        Files.writeString(jsonPath, GSON.toJson(jsonRoot) + "\n", StandardCharsets.UTF_8);
        Files.writeString(starterPath, CustomMenuManager.buildStarterExplicitMenuJson("Custom Pack Menu", settings), StandardCharsets.UTF_8);

        SkyHubClient.LOGGER.info(
            "[SkyHub] Dumped config menu tree ({} settings, {} mods, {} Other, {} duplicate groups) to {}",
            settings.size(), mods.size(), totalOther, duplicateFindings.size(), textPath
        );

        return new DumpResult(
            textPath,
            jsonPath,
            mods.size(),
            settings.size(),
            hudWidgetCount,
            totalOther,
            duplicateFindings.size(),
            ambiguousFindings.size()
        );
    }

    private static void collectSectionDiagnostics(
        String topTitle,
        List<SettingTreeBuilder.SectionNode> roots,
        List<String> duplicateFindings,
        List<String> ambiguousFindings
    ) {
        for (SettingTreeBuilder.SectionNode root : roots) {
            inspectNodeDiagnostics(topTitle + " > " + root.title(), root, duplicateFindings, ambiguousFindings);
        }
    }

    private static void inspectNodeDiagnostics(
        String path,
        SettingTreeBuilder.SectionNode node,
        List<String> duplicateFindings,
        List<String> ambiguousFindings
    ) {
        List<SettingTreeBuilder.VisibleRow> rows = SettingTreeBuilder.flatten(List.of(node), Set.of(), true);
        // Only inspect direct SettingItemRows of this node (depth == node.depth() + 1)
        Map<String, List<SettingEntry>> byDisplayTitle = new LinkedHashMap<>();
        int directDepth = node.hideHeader() ? node.depth() : node.depth() + 1;
        for (SettingTreeBuilder.VisibleRow row : rows) {
            if (row instanceof SettingTreeBuilder.SettingItemRow item && item.depth() == directDepth) {
                String dt = item.displayTitle();
                byDisplayTitle.computeIfAbsent(dt.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(item.entry());
                String leafCtx = item.entry().leafContext();
                boolean qualifiedByParentHeader = !node.hideHeader()
                    && !leafCtx.isEmpty()
                    && leafCtx.equalsIgnoreCase(node.title());
                if (!qualifiedByParentHeader && SettingEntry.isAmbiguousName(dt) && !dt.contains(" \u2014 ")) {
                    ambiguousFindings.add(path + " :: [" + item.entry().modId() + "] \"" + dt
                        + "\" (native: " + item.entry().breadcrumb() + ")");
                }
            }
        }
        for (Map.Entry<String, List<SettingEntry>> e : byDisplayTitle.entrySet()) {
            if (e.getValue().size() > 1) {
                List<String> mods = e.getValue().stream().map(SettingEntry::modId).distinct().toList();
                duplicateFindings.add(path + " :: \"" + e.getValue().getFirst().contextualNameIfAmbiguous()
                    + "\" x" + e.getValue().size() + " (" + String.join(", ", mods) + ")");
            }
        }
        for (SettingTreeBuilder.SectionNode child : node.children().values()) {
            inspectNodeDiagnostics(path + " > " + child.title(), child, duplicateFindings, ambiguousFindings);
        }
    }

    private static String buildTextReport(
        String layoutName,
        List<ModEntry> mods,
        List<SettingEntry> settings,
        int hudWidgetCount,
        List<CustomMenuManager.EvaluatedSection> evaluated,
        List<Map<String, Object>> sectionSummaries,
        int totalOther,
        List<String> duplicateFindings,
        List<String> ambiguousFindings
    ) {
        StringBuilder sb = new StringBuilder(65536);
        sb.append("# SkyHub Config Menu Tree Dump\n");
        sb.append("Generated: ").append(Instant.now()).append('\n');
        sb.append("Layout: ").append(layoutName).append('\n');
        sb.append("Totals: ").append(settings.size()).append(" settings, ")
          .append(hudWidgetCount).append(" HUD widgets, ")
          .append(mods.size()).append(" mods\n");
        sb.append("Diagnostics: ")
          .append(totalOther).append(" in 'Other' buckets, ")
          .append(duplicateFindings.size()).append(" duplicate display-title groups, ")
          .append(ambiguousFindings.size()).append(" bare ambiguous titles\n\n");

        sb.append("## Section Summary\n");
        for (Map<String, Object> s : sectionSummaries) {
            int total = (int) s.get("totalSettings");
            int other = (int) s.get("otherBucketSettings");
            int pct = total > 0 ? Math.round(100f * other / total) : 0;
            sb.append(String.format(Locale.ROOT, "  - %-22s %4d settings | %2d subsections | Other: %3d (%2d%%)%n",
                s.get("title"), total, (int) s.get("subsections"), other, pct));
        }

        if (!duplicateFindings.isEmpty()) {
            sb.append("\n## Duplicate Display Titles Within Same Section (").append(duplicateFindings.size()).append(")\n");
            for (String f : duplicateFindings) {
                sb.append("  - ").append(f).append('\n');
            }
        }

        if (!ambiguousFindings.isEmpty()) {
            sb.append("\n## Remaining Bare Ambiguous Titles (").append(ambiguousFindings.size()).append(")\n");
            for (String f : ambiguousFindings) {
                sb.append("  - ").append(f).append('\n');
            }
        }

        sb.append("\n## By-Type Menu Tree\n");
        for (CustomMenuManager.EvaluatedSection sec : evaluated) {
            sb.append("\n=== ").append(sec.title()).append(" (").append(sec.entries().size()).append(") ===\n");
            List<SettingTreeBuilder.VisibleRow> rows = SettingTreeBuilder.flatten(sec.roots(), Set.of(), true);
            for (SettingTreeBuilder.VisibleRow row : rows) {
                String indent = "  ".repeat(row.depth() + 1);
                if (row instanceof SettingTreeBuilder.SectionHeaderRow hdr) {
                    sb.append(indent).append("▸ ").append(hdr.node().title())
                      .append(" (").append(hdr.node().totalSettings()).append(")");
                    if (hdr.node().modulePath() != null && !hdr.node().modulePath().isBlank()) {
                        sb.append("  [").append(hdr.node().modulePath()).append("]");
                    }
                    sb.append('\n');
                } else if (row instanceof SettingTreeBuilder.NoticeItemRow nr) {
                    SettingTreeBuilder.NoticeEntry n = nr.notice();
                    sb.append(indent).append("! ");
                    if (n.badge() != null && !n.badge().isBlank()) {
                        sb.append("[").append(n.badge()).append("] ");
                    }
                    sb.append(n.title());
                    if (n.detail() != null && !n.detail().isBlank()) {
                        sb.append(" — ").append(n.detail());
                    }
                    sb.append('\n');
                } else if (row instanceof SettingTreeBuilder.SettingItemRow item) {
                    SettingEntry e = item.entry();
                    String badge = ModCatalog.shortLabel(e.modId(), e.modName());
                    sb.append(indent).append("• [").append(badge).append("] ")
                      .append(item.displayTitle())
                      .append("  {path: ").append(e.modulePath())
                      .append(" | native: ").append(e.breadcrumb());
                    if (!item.displayTitle().equals(e.name())) {
                        sb.append(" | raw: ").append(e.name());
                    }
                    sb.append(" | ").append(e.type()).append("}\n");
                }
            }
        }

        sb.append("\n## Per-Mod Native Sidebar Categories\n");
        Map<String, List<SettingEntry>> byMod = new LinkedHashMap<>();
        for (SettingEntry s : settings) {
            byMod.computeIfAbsent(s.modId(), k -> new ArrayList<>()).add(s);
        }
        for (ModEntry m : mods) {
            List<SettingEntry> ms = byMod.getOrDefault(m.modId(), List.of());
            sb.append("\n=== ").append(m.displayName()).append(" (").append(m.modId()).append(") — ")
              .append(ms.size()).append(" settings, ").append(m.hudWidgetCount()).append(" HUDs [")
              .append(m.adapterName()).append(" / ").append(m.health()).append("] ===\n");
            Map<String, Integer> catCounts = new LinkedHashMap<>();
            for (SettingEntry s : ms) {
                String c = (s.category() != null && !s.category().isBlank()) ? s.category().trim() : "General";
                catCounts.merge(c, 1, Integer::sum);
            }
            for (Map.Entry<String, Integer> ce : catCounts.entrySet()) {
                sb.append("  - ").append(ce.getKey()).append(" (").append(ce.getValue()).append(")\n");
            }
        }

        return sb.toString();
    }

    private static Map<String, Object> buildJsonReport(
        String layoutName,
        List<ModEntry> mods,
        List<SettingEntry> settings,
        int hudWidgetCount,
        List<CustomMenuManager.EvaluatedSection> evaluated,
        List<Map<String, Object>> sectionSummaries,
        int totalOther,
        List<String> duplicateFindings,
        List<String> ambiguousFindings
    ) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("generatedAt", Instant.now().toString());
        root.put("layout", layoutName);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalMods", mods.size());
        summary.put("totalSettings", settings.size());
        summary.put("totalHudWidgets", hudWidgetCount);
        summary.put("totalOtherBucketSettings", totalOther);
        summary.put("duplicateTitleGroups", duplicateFindings.size());
        summary.put("bareAmbiguousTitles", ambiguousFindings.size());
        summary.put("sections", sectionSummaries);
        root.put("summary", summary);

        root.put("duplicateTitles", duplicateFindings);
        root.put("bareAmbiguousTitles", ambiguousFindings);

        List<Map<String, Object>> byTypeList = new ArrayList<>();
        for (CustomMenuManager.EvaluatedSection sec : evaluated) {
            Map<String, Object> secObj = new LinkedHashMap<>();
            secObj.put("id", sec.id());
            secObj.put("title", sec.title());
            secObj.put("count", sec.entries().size());
            List<Map<String, Object>> rootNodes = new ArrayList<>();
            for (SettingTreeBuilder.SectionNode node : sec.roots()) {
                rootNodes.add(nodeToJson(node));
            }
            secObj.put("sections", rootNodes);
            byTypeList.add(secObj);
        }
        root.put("byType", byTypeList);

        Map<String, List<SettingEntry>> byMod = new LinkedHashMap<>();
        for (SettingEntry s : settings) {
            byMod.computeIfAbsent(s.modId(), k -> new ArrayList<>()).add(s);
        }
        List<Map<String, Object>> modsList = new ArrayList<>();
        for (ModEntry m : mods) {
            List<SettingEntry> ms = byMod.getOrDefault(m.modId(), List.of());
            Map<String, Integer> catCounts = new LinkedHashMap<>();
            for (SettingEntry s : ms) {
                String c = (s.category() != null && !s.category().isBlank()) ? s.category().trim() : "General";
                catCounts.merge(c, 1, Integer::sum);
            }
            Map<String, Object> modObj = new LinkedHashMap<>();
            modObj.put("modId", m.modId());
            modObj.put("displayName", m.displayName());
            modObj.put("adapter", m.adapterName());
            modObj.put("health", m.health().name());
            modObj.put("settingCount", ms.size());
            modObj.put("hudWidgetCount", m.hudWidgetCount());
            modObj.put("nativeCategories", catCounts);
            modsList.add(modObj);
        }
        root.put("byMod", modsList);

        // Complete layout-independent inventory (includes hidden & unplaced settings)
        List<Map<String, Object>> allSettingsList = new ArrayList<>(settings.size());
        for (SettingEntry s : settings) {
            Map<String, Object> so = new LinkedHashMap<>();
            so.put("id", s.id());
            so.put("modId", s.modId());
            so.put("category", s.category());
            so.put("subcategory", s.subcategory());
            so.put("rawName", s.name());
            so.put("leafTitle", s.leafContext().isBlank() ? s.category() : s.leafContext());
            so.put("type", s.type().name());
            so.put("modulePath", s.modulePath());
            so.put("settingPath", s.settingPath());
            allSettingsList.add(so);
        }
        root.put("allSettings", allSettingsList);

        return root;
    }

    private static Map<String, Object> nodeToJson(SettingTreeBuilder.SectionNode node) {
        Map<String, Object> obj = new LinkedHashMap<>();
        obj.put("title", node.title());
        if (node.modulePath() != null && !node.modulePath().isBlank()) {
            obj.put("modulePath", node.modulePath());
        }
        if (node.hideHeader()) {
            obj.put("inline", true);
        }
        obj.put("totalSettings", node.totalSettings());

        if (!node.notices().isEmpty()) {
            List<Map<String, Object>> notices = new ArrayList<>();
            for (SettingTreeBuilder.NoticeEntry n : node.notices()) {
                Map<String, Object> no = new LinkedHashMap<>();
                no.put("title", n.title());
                if (n.badge() != null && !n.badge().isBlank()) no.put("badge", n.badge());
                if (n.detail() != null && !n.detail().isBlank()) no.put("detail", n.detail());
                if (n.copyValue() != null && !n.copyValue().isBlank()) no.put("copyValue", n.copyValue());
                if (n.targetModId() != null && !n.targetModId().isBlank()) no.put("targetModId", n.targetModId());
                notices.add(no);
            }
            obj.put("notices", notices);
        }

        List<SettingTreeBuilder.VisibleRow> flat = SettingTreeBuilder.flatten(List.of(node), Set.of(), true);
        int directDepth = node.hideHeader() ? node.depth() : node.depth() + 1;
        List<Map<String, Object>> entries = new ArrayList<>();
        for (SettingTreeBuilder.VisibleRow row : flat) {
            if (row instanceof SettingTreeBuilder.SettingItemRow item && item.depth() == directDepth) {
                SettingEntry e = item.entry();
                Map<String, Object> eo = new LinkedHashMap<>();
                eo.put("displayTitle", item.displayTitle());
                eo.put("rawName", e.name());
                eo.put("modId", e.modId());
                eo.put("category", e.category());
                eo.put("subcategory", e.subcategory());
                eo.put("type", e.type().name());
                eo.put("classified", FeatureCategory.classify(e).name());
                eo.put("modulePath", e.modulePath());
                eo.put("settingPath", e.settingPath());
                eo.put("id", e.id());
                entries.add(eo);
            }
        }
        if (!entries.isEmpty()) {
            obj.put("entries", entries);
        }

        if (!node.children().isEmpty()) {
            List<Map<String, Object>> children = new ArrayList<>();
            for (SettingTreeBuilder.SectionNode child : node.children().values()) {
                children.add(nodeToJson(child));
            }
            obj.put("children", children);
        }
        return obj;
    }
}
