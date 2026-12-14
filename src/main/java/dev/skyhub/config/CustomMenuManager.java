package dev.skyhub.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import dev.skyhub.SkyHubClient;
import dev.skyhub.model.AdapterHealth;
import dev.skyhub.model.FeatureCategory;
import dev.skyhub.model.ModCatalog;
import dev.skyhub.model.ModEntry;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.ui.SettingTreeBuilder;
import dev.skyhub.ui.SkyHubTheme;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Loads the bundled {@code Default} menu layout from the jar and discovers user/modpack
 * custom menu layouts in {@code config/skyhub/menus/*.json} (and {@code *.jsonc}).
 * Supports lenient JSON (comments + trailing commas), explicit module-path trees,
 * trailing {@code .*} inline unwrapping, {@code Hidden} exclusions, and automatic
 * {@code Warnings} (adapter issues, unmatched paths, and unplaced modules).
 */
public final class CustomMenuManager {
    public static final String WARNINGS_SECTION_ID = "__warnings__";
    private static final String BUNDLED_DEFAULT_RESOURCE = "/assets/skyhub/menus/default.jsonc";

    private static final int[] AUTO_SECTION_COLORS = {
        0xFFA855F7, 0xFF06B6D4, 0xFF22C55E, 0xFF3B82F6, 0xFFEF4444,
        0xFFF97316, 0xFFD946EF, 0xFF10B981, 0xFFF43F5E, 0xFFF59E0B,
        0xFFEAB308, 0xFF6366F1, 0xFF38BDF8
    };

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final CustomMenuManager INSTANCE = new CustomMenuManager();
    private static volatile CustomMenuLayout cachedDefaultLayout = null;

    public record LoadedMenu(String fileName, CustomMenuLayout layout) {
        public String displayName() {
            if (layout != null && layout.name != null && !layout.name.isBlank()) {
                return layout.name;
            }
            return fileName.replaceFirst("\\.jsonc?$", "");
        }
    }

    public record EvaluatedSection(
        String id,
        String title,
        String subtitle,
        int accentColor,
        boolean dividerAfter,
        List<SettingEntry> entries,
        List<SettingTreeBuilder.SectionNode> roots,
        int sidebarCount,
        boolean isWarnings
    ) {
        public EvaluatedSection(
            String id,
            String title,
            String subtitle,
            int accentColor,
            boolean dividerAfter,
            List<SettingEntry> entries,
            List<SettingTreeBuilder.SectionNode> roots
        ) {
            this(id, title, subtitle, accentColor, dividerAfter, entries, roots, entries.size(), false);
        }

        public EvaluatedSection withDividerAfter(boolean divider) {
            return new EvaluatedSection(id, title, subtitle, accentColor, divider, entries, roots, sidebarCount, isWarnings);
        }
    }

    public record EvaluationResult(
        List<EvaluatedSection> sections,
        Set<String> hiddenSettingIds,
        List<String> unplacedModulePaths,
        List<String> stalePaths,
        int adapterIssueCount
    ) {
        public static final EvaluationResult EMPTY =
            new EvaluationResult(List.of(), Set.of(), List.of(), List.of(), 0);

        public boolean hasWarnings() {
            return sections.stream().anyMatch(EvaluatedSection::isWarnings);
        }
    }

    private List<LoadedMenu> loadedMenus = List.of();
    private boolean initialized = false;

    private CustomMenuManager() {}

    public static CustomMenuManager getInstance() {
        return INSTANCE;
    }

    public static Path menusDir() {
        return FabricLoader.getInstance().getConfigDir().resolve("skyhub").resolve("menus");
    }

    public void ensureInitialized() {
        if (!initialized) {
            reload();
        }
    }

    public void reload() {
        reloadFrom(menusDir());
    }

    public void reloadFrom(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException t) {
            SkyHubClient.LOGGER.warn("[SkyHub] Could not initialize menus directory {}: {}", dir, t.toString());
        }

        List<LoadedMenu> menus = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> jsonFiles = files
                .filter(Files::isRegularFile)
                .filter(p -> {
                    String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                    return n.endsWith(".json") || n.endsWith(".jsonc");
                })
                .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                .toList();

            for (Path file : jsonFiles) {
                String fileName = file.getFileName().toString();
                try {
                    String raw = Files.readString(file);
                    if (isLegacyRuleLayoutJson(raw)) {
                        SkyHubClient.LOGGER.warn(
                            "[SkyHub] Skipping incompatible legacy menu '{}'. Delete it or migrate it to the new explicit module-path format (using bundled Default layout instead).",
                            fileName
                        );
                        continue;
                    }
                    CustomMenuLayout layout = parseLenient(raw);
                    if (layout != null && layout.hasContent()) {
                        menus.add(new LoadedMenu(fileName, layout));
                    }
                } catch (Throwable t) {
                    SkyHubClient.LOGGER.warn("[SkyHub] Skipping invalid custom menu '{}': {}", fileName, t.toString());
                }
            }
        } catch (IOException t) {
            SkyHubClient.LOGGER.warn("[SkyHub] Could not scan menus directory {}: {}", dir, t.toString());
        }

        this.loadedMenus = List.copyOf(menus);
        this.initialized = true;
    }

    public static CustomMenuLayout parseLenient(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) return null;
        String sanitized = stripCommentsAndTrailingCommas(rawJson);
        JsonReader reader = new JsonReader(new StringReader(sanitized));
        reader.setStrictness(Strictness.LENIENT);
        JsonElement rootEl = JsonParser.parseReader(reader);
        if (rootEl == null || !rootEl.isJsonObject()) {
            return null;
        }
        JsonObject root = rootEl.getAsJsonObject();
        if (isLegacyRuleLayout(root)) {
            return null;
        }
        return parseExplicitLayout(root);
    }

    public static boolean isLegacyRuleLayoutJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) return false;
        try {
            String sanitized = stripCommentsAndTrailingCommas(rawJson);
            JsonReader reader = new JsonReader(new StringReader(sanitized));
            reader.setStrictness(Strictness.LENIENT);
            JsonElement rootEl = JsonParser.parseReader(reader);
            return rootEl != null && rootEl.isJsonObject() && isLegacyRuleLayout(rootEl.getAsJsonObject());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isLegacyRuleLayout(JsonObject root) {
        if (!root.has("sections") || !root.get("sections").isJsonArray()) {
            return false;
        }
        var arr = root.getAsJsonArray("sections");
        if (arr.isEmpty()) {
            return root.has("catchAllSectionId");
        }
        JsonElement first = arr.get(0);
        if (!first.isJsonObject()) {
            return false;
        }
        JsonObject obj = first.getAsJsonObject();
        return obj.has("match") || obj.has("autoGroupByMod")
            || (obj.has("id") && obj.has("title"));
    }

    private static CustomMenuLayout parseExplicitLayout(JsonObject root) {
        CustomMenuLayout layout = new CustomMenuLayout();
        layout.name = "";
        layout.description = "";
        layout.explicitSections = new ArrayList<>();
        layout.hidden = new ArrayList<>();

        if (root.has("name") && root.get("name").isJsonPrimitive()) {
            layout.name = root.get("name").getAsString().trim();
        } else if (root.has("_name") && root.get("_name").isJsonPrimitive()) {
            layout.name = root.get("_name").getAsString().trim();
        }

        if (root.has("description") && root.get("description").isJsonPrimitive()) {
            layout.description = root.get("description").getAsString().trim();
        } else if (root.has("_description") && root.get("_description").isJsonPrimitive()) {
            layout.description = root.get("_description").getAsString().trim();
        }

        for (Map.Entry<String, JsonElement> e : root.entrySet()) {
            if (e.getKey().equalsIgnoreCase("hidden")) {
                collectHiddenPaths(e.getValue(), layout.hidden);
            }
        }

        JsonObject sectionSource = (root.has("sections") && root.get("sections").isJsonObject())
            ? root.getAsJsonObject("sections")
            : root;

        Map<String, CustomMenuLayout.ExplicitSection> topByKey = new LinkedHashMap<>();

        for (Map.Entry<String, JsonElement> e : sectionSource.entrySet()) {
            String key = e.getKey().trim();
            JsonElement val = e.getValue();
            if (key.isEmpty() || val == null || val.isJsonNull()) continue;

            if (sectionSource == root && val.isJsonPrimitive()
                && (key.equalsIgnoreCase("name") || key.equalsIgnoreCase("_name")
                    || key.equalsIgnoreCase("description") || key.equalsIgnoreCase("_description"))) {
                continue;
            }
            if (key.equalsIgnoreCase("hidden")) {
                if (sectionSource != root) {
                    collectHiddenPaths(val, layout.hidden);
                }
                continue;
            }

            List<String> segments = splitSectionKey(key);
            if (segments.isEmpty()) continue;

            String topTitle = segments.getFirst();
            String slug = SettingEntry.slugifySegment(topTitle);
            String topLookup = slug.isEmpty() ? topTitle.toLowerCase(Locale.ROOT) : slug;
            CustomMenuLayout.ExplicitSection topSec = topByKey.computeIfAbsent(topLookup, k -> {
                CustomMenuLayout.ExplicitSection s = new CustomMenuLayout.ExplicitSection();
                s.id = slug.isEmpty() ? ("section_" + topByKey.size()) : slug;
                s.title = topTitle;
                return s;
            });

            CustomMenuLayout.ExplicitSection target = resolveSubsectionChain(topSec, segments.subList(1, segments.size()));
            parseSectionBody(target, val);
        }

        layout.explicitSections.addAll(topByKey.values());
        return layout;
    }

    private static List<String> splitSectionKey(String rawKey) {
        String[] parts = rawKey.split("\\.");
        List<String> out = new ArrayList<>(parts.length);
        for (String p : parts) {
            String trimmed = p.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static CustomMenuLayout.ExplicitSection resolveSubsectionChain(
        CustomMenuLayout.ExplicitSection parent,
        List<String> childTitles
    ) {
        CustomMenuLayout.ExplicitSection current = parent;
        for (String title : childTitles) {
            String slug = SettingEntry.slugifySegment(title);
            CustomMenuLayout.ExplicitSection found = null;
            for (CustomMenuLayout.ExplicitItem item : current.items) {
                if (item instanceof CustomMenuLayout.SubsectionRef sub) {
                    String existingSlug = SettingEntry.slugifySegment(sub.section().title);
                    boolean same = (!slug.isEmpty() && slug.equals(existingSlug))
                        || sub.section().title.equalsIgnoreCase(title);
                    if (same) {
                        found = sub.section();
                        break;
                    }
                }
            }
            if (found == null) {
                found = new CustomMenuLayout.ExplicitSection();
                found.id = slug;
                found.title = title;
                current.items.add(new CustomMenuLayout.SubsectionRef(found));
            }
            current = found;
        }
        return current;
    }

    private static void parseSectionBody(CustomMenuLayout.ExplicitSection target, JsonElement val) {
        if (val == null || val.isJsonNull()) return;

        if (val.isJsonPrimitive()) {
            String path = val.getAsString().trim();
            if (!path.isEmpty()) {
                target.items.add(new CustomMenuLayout.ModuleRef(path, null));
            }
            return;
        }

        if (val.isJsonArray()) {
            for (JsonElement el : val.getAsJsonArray()) {
                if (el == null || el.isJsonNull()) continue;
                if (el.isJsonPrimitive()) {
                    String path = el.getAsString().trim();
                    if (!path.isEmpty()) {
                        target.items.add(new CustomMenuLayout.ModuleRef(path, null));
                    }
                } else if (el.isJsonObject()) {
                    parseSectionObjectEntries(target, el.getAsJsonObject());
                } else if (el.isJsonArray()) {
                    parseSectionBody(target, el);
                }
            }
            return;
        }

        if (val.isJsonObject()) {
            parseSectionObjectEntries(target, val.getAsJsonObject());
        }
    }

    private static void parseSectionObjectEntries(CustomMenuLayout.ExplicitSection target, JsonObject obj) {
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            String key = e.getKey().trim();
            JsonElement val = e.getValue();
            if (key.isEmpty() || val == null || val.isJsonNull()) continue;

            if (val.isJsonPrimitive()) {
                if (key.equalsIgnoreCase("_color")) {
                    target.color = val.getAsString().trim();
                    continue;
                }
                if (key.equalsIgnoreCase("_subtitle")) {
                    target.subtitle = val.getAsString().trim();
                    continue;
                }
                if (key.equalsIgnoreCase("_dividerAfter")) {
                    try {
                        target.dividerAfter = val.getAsBoolean();
                    } catch (Exception ignored) {
                    }
                    continue;
                }
                String path = val.getAsString().trim();
                if (!path.isEmpty()) {
                    target.items.add(new CustomMenuLayout.ModuleRef(path, key));
                }
            } else if (key.equalsIgnoreCase("_items")) {
                parseSectionBody(target, val);
            } else if (val.isJsonArray() || val.isJsonObject()) {
                List<String> subSegments = splitSectionKey(key);
                if (!subSegments.isEmpty()) {
                    CustomMenuLayout.ExplicitSection child = resolveSubsectionChain(target, subSegments);
                    parseSectionBody(child, val);
                }
            }
        }
    }

    private static void collectHiddenPaths(JsonElement val, List<String> out) {
        if (val == null || val.isJsonNull()) return;
        if (val.isJsonPrimitive()) {
            String s = val.getAsString().trim();
            if (!s.isEmpty()) out.add(s);
        } else if (val.isJsonArray()) {
            for (JsonElement el : val.getAsJsonArray()) {
                collectHiddenPaths(el, out);
            }
        } else if (val.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : val.getAsJsonObject().entrySet()) {
                collectHiddenPaths(e.getValue(), out);
            }
        }
    }

    /**
     * Strips // line comments, /* block comments * /, and trailing commas before } or ]
     * while preserving string literals untouched.
     */
    static String stripCommentsAndTrailingCommas(String input) {
        StringBuilder noComments = new StringBuilder(input.length());
        boolean inString = false;
        boolean escape = false;
        int len = input.length();

        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (inString) {
                noComments.append(c);
                if (escape) {
                    escape = false;
                } else if (c == '\\') {
                    escape = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
                noComments.append(c);
            } else if (c == '/' && i + 1 < len && input.charAt(i + 1) == '/') {
                i += 2;
                while (i < len && input.charAt(i) != '\n') i++;
                if (i < len) noComments.append('\n');
            } else if (c == '/' && i + 1 < len && input.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(input.charAt(i) == '*' && input.charAt(i + 1) == '/')) i++;
                i++;
            } else {
                noComments.append(c);
            }
        }

        String s = noComments.toString();
        StringBuilder out = new StringBuilder(s.length());
        inString = false;
        escape = false;
        int slen = s.length();

        for (int i = 0; i < slen; i++) {
            char c = s.charAt(i);
            if (inString) {
                out.append(c);
                if (escape) escape = false;
                else if (c == '\\') escape = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
            } else if (c == ',') {
                int j = i + 1;
                while (j < slen && Character.isWhitespace(s.charAt(j))) j++;
                if (j < slen && (s.charAt(j) == '}' || s.charAt(j) == ']')) {
                    continue;
                }
                out.append(c);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    public List<LoadedMenu> menus() {
        ensureInitialized();
        return loadedMenus;
    }

    public LoadedMenu findByFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) return null;
        ensureInitialized();
        for (LoadedMenu m : loadedMenus) {
            if (m.fileName().equalsIgnoreCase(fileName)) {
                return m;
            }
        }
        return null;
    }

    /**
     * Loads the bundled {@code Default} menu layout shipped inside the SkyHub jar.
     */
    public static CustomMenuLayout defaultLayout() {
        CustomMenuLayout cached = cachedDefaultLayout;
        if (cached != null) return cached;
        CustomMenuLayout parsed = parseLenient(loadBundledDefaultJson());
        if (parsed != null && parsed.hasContent()) {
            cachedDefaultLayout = parsed;
            return parsed;
        }
        return new CustomMenuLayout();
    }

    public static String loadBundledDefaultJson() {
        try (InputStream in = CustomMenuManager.class.getResourceAsStream(BUNDLED_DEFAULT_RESOURCE)) {
            if (in != null) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
        }
        return "{\"name\": \"Default\"}\n";
    }

    /**
     * Generates a ready-to-edit explicit menu JSONC file populated with all currently discovered
     * module paths grouped by primary FeatureCategory (each module emitted once).
     */
    public static String buildStarterExplicitMenuJson(String menuName, List<SettingEntry> settings) {
        Map<String, List<SettingEntry>> byModule = new LinkedHashMap<>();
        for (SettingEntry s : settings) {
            byModule.computeIfAbsent(s.modulePath(), k -> new ArrayList<>()).add(s);
        }

        Map<String, LinkedHashSet<String>> byCategory = new LinkedHashMap<>();
        for (FeatureCategory cat : FeatureCategory.values()) {
            byCategory.put(cat.displayName(), new LinkedHashSet<>());
        }
        for (Map.Entry<String, List<SettingEntry>> me : byModule.entrySet()) {
            FeatureCategory primary = pickPrimaryCategory(me.getValue());
            byCategory.computeIfAbsent(primary.displayName(), k -> new LinkedHashSet<>()).add(me.getKey());
        }

        StringBuilder sb = new StringBuilder(8192);
        sb.append("// SkyHub Custom Pack Menu (lenient JSON: // comments & trailing commas supported)\n");
        sb.append("// Drop this file into config/skyhub/menus/ and select it in /skyhub settings -> Menu.\n");
        sb.append("// Syntax:\n");
        sb.append("//   \"mod.category.module\"                    -> collapsible card with default name\n");
        sb.append("//   \"mod.category.module.*\"                  -> unwrap settings inline (no card wrapper)\n");
        sb.append("//   { \"Custom Name\": \"mod.category.module\" } -> collapsible card with custom label\n");
        sb.append("//   { \"Subsection\": [ ... ] }                -> nested collapsible section (exact order)\n");
        sb.append("//   \"Hidden\": [ \"mod.category.module\" ]      -> hide modules from SkyHub & search\n");
        sb.append("{\n");
        sb.append("  \"name\": ").append(GSON.toJson(menuName == null || menuName.isBlank() ? "Custom Pack Menu" : menuName)).append(",\n\n");

        for (Map.Entry<String, LinkedHashSet<String>> entry : byCategory.entrySet()) {
            if (entry.getValue().isEmpty()) continue;
            sb.append("  ").append(GSON.toJson(entry.getKey())).append(": [\n");
            for (String modPath : entry.getValue()) {
                sb.append("    ").append(GSON.toJson(modPath)).append(",\n");
            }
            sb.append("  ],\n\n");
        }

        sb.append("  \"Hidden\": [\n");
        sb.append("    // Add module paths here to hide redundant or pack-disabled features\n");
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static FeatureCategory pickPrimaryCategory(List<SettingEntry> moduleSettings) {
        Map<FeatureCategory, Integer> counts = new LinkedHashMap<>();
        for (SettingEntry s : moduleSettings) {
            counts.merge(FeatureCategory.classify(s), 1, Integer::sum);
        }
        FeatureCategory best = FeatureCategory.GENERAL;
        int bestCount = -1;
        for (Map.Entry<FeatureCategory, Integer> e : counts.entrySet()) {
            FeatureCategory cat = e.getKey();
            int c = e.getValue();
            boolean beatsCurrent = c > bestCount
                || (c == bestCount && best == FeatureCategory.GENERAL && cat != FeatureCategory.GENERAL);
            if (beatsCurrent) {
                best = cat;
                bestCount = c;
            }
        }
        return best;
    }

    public static List<EvaluatedSection> evaluate(CustomMenuLayout layout, List<SettingEntry> scopedSettings) {
        return evaluateFull(layout, scopedSettings, List.of()).sections();
    }

    /**
     * Evaluates a CustomMenuLayout against scoped settings and mods, returning sections,
     * hidden setting IDs, and automatic Warnings (adapter issues, unmatched paths, unplaced modules).
     */
    public static EvaluationResult evaluateFull(
        CustomMenuLayout layout,
        List<SettingEntry> scopedSettings,
        List<ModEntry> scopedMods
    ) {
        if (layout == null || !layout.hasContent()) {
            return EvaluationResult.EMPTY;
        }
        List<SettingEntry> safeSettings = scopedSettings != null ? scopedSettings : List.of();
        List<ModEntry> safeMods = scopedMods != null ? scopedMods : List.of();

        List<CompiledModuleRule> moduleRules = new ArrayList<>();
        Map<CustomMenuLayout.ModuleRef, CompiledModuleRule> ruleByRef = new IdentityHashMap<>();
        for (CustomMenuLayout.ExplicitSection sec : layout.explicitSections) {
            collectModuleRules(sec, sec.title, moduleRules, ruleByRef);
        }

        List<CompiledHiddenRule> hiddenRules = new ArrayList<>();
        if (layout.hidden != null) {
            for (String h : layout.hidden) {
                if (h != null && !h.isBlank()) {
                    hiddenRules.add(new CompiledHiddenRule(h));
                }
            }
        }

        Set<String> hiddenSettingIds = new LinkedHashSet<>();
        List<SettingEntry> unplacedSettings = new ArrayList<>();

        for (SettingEntry entry : safeSettings) {
            String[] setSegs = normalizePathSegments(entry.settingPath());
            String[] modSegs = normalizePathSegments(entry.modulePath());

            CompiledModuleRule bestRule = null;
            int bestRuleScore = -1;
            for (CompiledModuleRule rule : moduleRules) {
                int score = matchPathSpecificity(rule.normalizedPattern, rule.normalizedSegments, rule.hasWildcard, entry, setSegs, modSegs);
                if (score > 0) {
                    rule.anyMatch = true;
                }
                if (score > bestRuleScore) {
                    bestRuleScore = score;
                    bestRule = rule;
                }
            }

            CompiledHiddenRule bestHidden = null;
            int bestHiddenScore = -1;
            for (CompiledHiddenRule hr : hiddenRules) {
                int score = matchPathSpecificity(hr.rawPath, hr.normalizedSegments, hr.hasWildcard, entry, setSegs, modSegs);
                if (score > 0) {
                    hr.anyMatch = true;
                }
                if (score > bestHiddenScore) {
                    bestHiddenScore = score;
                    bestHidden = hr;
                }
            }

            if (bestHidden != null && bestHiddenScore >= bestRuleScore) {
                hiddenSettingIds.add(entry.id());
            } else if (bestRule != null) {
                bestRule.matchedEntries.add(entry);
            } else {
                unplacedSettings.add(entry);
            }
        }

        // Build evaluated sidebar sections in declared order
        List<EvaluatedSection> sections = new ArrayList<>(layout.explicitSections.size() + 1);
        for (int i = 0; i < layout.explicitSections.size(); i++) {
            CustomMenuLayout.ExplicitSection sec = layout.explicitSections.get(i);
            String id = (sec.id != null && !sec.id.isBlank()) ? sec.id : ("section_" + i);
            String title = (sec.title != null && !sec.title.isBlank()) ? sec.title : id;
            String subtitle = sec.subtitle != null ? sec.subtitle : "";
            int accent = resolveExplicitSectionColor(sec, i);

            List<SettingEntry> sectionEntries = new ArrayList<>();
            List<SettingTreeBuilder.SectionNode> roots = buildExplicitRootNodes(sec, ruleByRef, accent, sectionEntries);
            for (SettingTreeBuilder.SectionNode root : roots) {
                recomputeTotal(root);
            }

            sections.add(new EvaluatedSection(
                id, title, subtitle, accent, sec.dividerAfter,
                List.copyOf(sectionEntries), List.copyOf(roots),
                sectionEntries.size(), false
            ));
        }

        // Collect Warnings: adapter issues + stale paths (for installed mods) + unplaced modules
        List<SettingTreeBuilder.NoticeEntry> adapterNotices = collectAdapterNotices(safeMods);
        boolean hasHardAdapterFailure = safeMods.stream().anyMatch(ModEntry::hasAdapterFailure);

        Set<String> installedModSlugs = new HashSet<>();
        for (ModEntry m : safeMods) {
            installedModSlugs.add(normalizeSegment(m.modId()));
        }
        for (SettingEntry s : safeSettings) {
            installedModSlugs.add(normalizeSegment(s.modId()));
        }

        List<String> stalePaths = new ArrayList<>();
        List<SettingTreeBuilder.NoticeEntry> staleNotices = new ArrayList<>();
        Set<String> seenStale = new HashSet<>();
        for (CompiledModuleRule rule : moduleRules) {
            if (rule.anyMatch || rule.normalizedSegments.length == 0) continue;
            if (rule.hasWildcard && !rule.unwrapInline && firstRawSegmentContainsWildcard(rule.normalizedPattern)) continue;
            if (installedModSlugs.contains(rule.normalizedSegments[0]) && seenStale.add(rule.normalizedPattern.toLowerCase(Locale.ROOT))) {
                stalePaths.add(rule.normalizedPattern);
                staleNotices.add(new SettingTreeBuilder.NoticeEntry(
                    "stale:" + rule.normalizedPattern,
                    rule.normalizedPattern,
                    "Matched 0 settings in \"" + rule.location + "\" (mod is loaded — path may be misspelled or renamed)",
                    "STALE",
                    SkyHubTheme.ACCENT_AMBER,
                    "Copy",
                    rule.normalizedPattern,
                    null
                ));
            }
        }
        for (CompiledHiddenRule hr : hiddenRules) {
            if (hr.anyMatch || hr.normalizedSegments.length == 0) continue;
            if (hr.hasWildcard && !isUnwrapWildcard(hr.rawPath) && firstRawSegmentContainsWildcard(hr.rawPath)) continue;
            if (installedModSlugs.contains(hr.normalizedSegments[0]) && seenStale.add(hr.rawPath.toLowerCase(Locale.ROOT))) {
                stalePaths.add(hr.rawPath);
                staleNotices.add(new SettingTreeBuilder.NoticeEntry(
                    "stale_hidden:" + hr.rawPath,
                    hr.rawPath,
                    "Matched 0 settings in \"Hidden\" (mod is loaded — path may be misspelled or renamed)",
                    "STALE",
                    SkyHubTheme.ACCENT_AMBER,
                    "Copy",
                    hr.rawPath,
                    null
                ));
            }
        }

        Map<String, List<SettingEntry>> unplacedByModule = new LinkedHashMap<>();
        for (SettingEntry s : unplacedSettings) {
            unplacedByModule.computeIfAbsent(s.modulePath(), k -> new ArrayList<>()).add(s);
        }
        List<String> unplacedModulePaths = List.copyOf(unplacedByModule.keySet());

        if (!adapterNotices.isEmpty() || !staleNotices.isEmpty() || !unplacedSettings.isEmpty()) {
            if (!sections.isEmpty()) {
                int lastIdx = sections.size() - 1;
                sections.set(lastIdx, sections.get(lastIdx).withDividerAfter(true));
            }

            List<SettingTreeBuilder.SectionNode> warnRoots = new ArrayList<>();
            if (!adapterNotices.isEmpty()) {
                SettingTreeBuilder.SectionNode adapterNode = new SettingTreeBuilder.SectionNode(
                    "warn_adapters", "Adapter Issues", 0,
                    hasHardAdapterFailure ? SkyHubTheme.ACCENT_RED : SkyHubTheme.ACCENT_AMBER, null
                );
                adapterNode.notices().addAll(adapterNotices);
                recomputeTotal(adapterNode);
                warnRoots.add(adapterNode);
            }

            if (!staleNotices.isEmpty()) {
                SettingTreeBuilder.SectionNode staleNode = new SettingTreeBuilder.SectionNode(
                    "warn_stale", "Unmatched Paths", 0, SkyHubTheme.ACCENT_AMBER, null
                );
                staleNode.notices().addAll(staleNotices);
                recomputeTotal(staleNode);
                warnRoots.add(staleNode);
            }

            if (!unplacedByModule.isEmpty()) {
                SettingTreeBuilder.SectionNode unplacedRoot = new SettingTreeBuilder.SectionNode(
                    "warn_unplaced", "Unplaced Modules", 0, SkyHubTheme.ACCENT_AMBER, null
                );
                int modIdx = 0;
                for (Map.Entry<String, List<SettingEntry>> me : unplacedByModule.entrySet()) {
                    List<SettingEntry> entries = me.getValue();
                    SettingEntry first = entries.getFirst();
                    String badge = ModCatalog.shortLabel(first.modId(), first.modName());
                    SettingTreeBuilder.SectionNode modNode = new SettingTreeBuilder.SectionNode(
                        "warn_unplaced\u001F" + (modIdx++),
                        readableModuleTitle(first),
                        1,
                        first.modAccentColor(),
                        badge
                    );
                    modNode.setModulePath(me.getKey());
                    modNode.entries().addAll(entries);
                    recomputeTotal(modNode);
                    unplacedRoot.children().put(modNode.key(), modNode);
                }
                recomputeTotal(unplacedRoot);
                warnRoots.add(unplacedRoot);
            }

            int warningCount = adapterNotices.size() + staleNotices.size() + unplacedModulePaths.size();
            String warnSubtitle = buildWarningsSubtitle(adapterNotices.size(), staleNotices.size(), unplacedModulePaths.size());
            int warnAccent = hasHardAdapterFailure ? SkyHubTheme.ACCENT_RED : SkyHubTheme.ACCENT_AMBER;

            sections.add(new EvaluatedSection(
                WARNINGS_SECTION_ID,
                "Warnings",
                warnSubtitle,
                warnAccent,
                false,
                List.copyOf(unplacedSettings),
                List.copyOf(warnRoots),
                warningCount,
                true
            ));
        }

        return new EvaluationResult(
            List.copyOf(sections),
            Set.copyOf(hiddenSettingIds),
            unplacedModulePaths,
            List.copyOf(stalePaths),
            adapterNotices.size()
        );
    }

    private static final class CompiledModuleRule {
        final CustomMenuLayout.ModuleRef ref;
        final String location;
        final String normalizedPattern;
        final String[] normalizedSegments;
        final boolean hasWildcard;
        final boolean unwrapInline;
        boolean anyMatch = false;
        final List<SettingEntry> matchedEntries = new ArrayList<>();

        CompiledModuleRule(CustomMenuLayout.ModuleRef ref, String location) {
            this.ref = ref;
            this.location = location;
            this.normalizedPattern = ref.path().trim();
            this.hasWildcard = this.normalizedPattern.contains("*");
            this.unwrapInline = isUnwrapWildcard(this.normalizedPattern);
            this.normalizedSegments = normalizePathSegments(
                this.unwrapInline ? stripTrailingDotStar(this.normalizedPattern) : this.normalizedPattern
            );
        }
    }

    private static final class CompiledHiddenRule {
        final String rawPath;
        final String[] normalizedSegments;
        final boolean hasWildcard;
        boolean anyMatch = false;

        CompiledHiddenRule(String rawPath) {
            this.rawPath = rawPath.trim();
            this.hasWildcard = this.rawPath.contains("*");
            this.normalizedSegments = normalizePathSegments(
                isUnwrapWildcard(this.rawPath) ? stripTrailingDotStar(this.rawPath) : this.rawPath
            );
        }
    }

    private static boolean isUnwrapWildcard(String pattern) {
        if (pattern == null || !pattern.endsWith(".*")) return false;
        String prefix = pattern.substring(0, pattern.length() - 2).trim();
        return !prefix.isEmpty();
    }

    private static String stripTrailingDotStar(String pattern) {
        return pattern.substring(0, pattern.length() - 2).trim();
    }

    private static void collectModuleRules(
        CustomMenuLayout.ExplicitSection sec,
        String location,
        List<CompiledModuleRule> out,
        Map<CustomMenuLayout.ModuleRef, CompiledModuleRule> byRef
    ) {
        if (sec == null || sec.items == null) return;
        for (CustomMenuLayout.ExplicitItem item : sec.items) {
            if (item instanceof CustomMenuLayout.ModuleRef ref) {
                CompiledModuleRule compiled = new CompiledModuleRule(ref, location);
                out.add(compiled);
                byRef.put(ref, compiled);
            } else if (item instanceof CustomMenuLayout.SubsectionRef sub) {
                collectModuleRules(sub.section(), location + " \u203A " + sub.section().title, out, byRef);
            }
        }
    }

    private static List<SettingTreeBuilder.SectionNode> buildExplicitRootNodes(
        CustomMenuLayout.ExplicitSection topSec,
        Map<CustomMenuLayout.ModuleRef, CompiledModuleRule> ruleByRef,
        int fallbackAccent,
        List<SettingEntry> sectionEntriesOut
    ) {
        List<SettingTreeBuilder.SectionNode> roots = new ArrayList<>();
        SettingTreeBuilder.SectionNode pendingInline = null;
        int idx = 0;

        for (CustomMenuLayout.ExplicitItem item : topSec.items) {
            String keyBase = "e" + (idx++);
            if (item instanceof CustomMenuLayout.SubsectionRef sub) {
                if (pendingInline != null && !pendingInline.entries().isEmpty()) {
                    recomputeTotal(pendingInline);
                    roots.add(pendingInline);
                    pendingInline = null;
                }
                SettingTreeBuilder.SectionNode subNode = buildExplicitSubNode(
                    sub.section(), ruleByRef, keyBase, 0, fallbackAccent, sectionEntriesOut
                );
                if (subNode != null && subNode.totalSettings() > 0) {
                    roots.add(subNode);
                }
            } else if (item instanceof CustomMenuLayout.ModuleRef ref) {
                CompiledModuleRule rule = ruleByRef.get(ref);
                if (rule == null || rule.matchedEntries.isEmpty()) continue;
                sectionEntriesOut.addAll(rule.matchedEntries);

                if (shouldUnwrapInline(rule)) {
                    if (pendingInline == null) {
                        pendingInline = new SettingTreeBuilder.SectionNode(
                            keyBase + "_inline", topSec.title, 0, fallbackAccent, null
                        );
                        pendingInline.setHideHeader(true);
                    }
                    for (SettingEntry e : rule.matchedEntries) {
                        pendingInline.addOrderedEntry(e);
                    }
                } else {
                    if (pendingInline != null && !pendingInline.entries().isEmpty()) {
                        recomputeTotal(pendingInline);
                        roots.add(pendingInline);
                        pendingInline = null;
                    }
                    roots.addAll(buildModuleRefNodes(rule, keyBase, 0));
                }
            }
        }

        if (pendingInline != null && !pendingInline.entries().isEmpty()) {
            recomputeTotal(pendingInline);
            roots.add(pendingInline);
        }
        return roots;
    }

    private static SettingTreeBuilder.SectionNode buildExplicitSubNode(
        CustomMenuLayout.ExplicitSection sec,
        Map<CustomMenuLayout.ModuleRef, CompiledModuleRule> ruleByRef,
        String keyPath,
        int depth,
        int parentAccent,
        List<SettingEntry> sectionEntriesOut
    ) {
        int accent = CustomMenuLayout.parseColor(sec.color, parentAccent);
        SettingTreeBuilder.SectionNode node = new SettingTreeBuilder.SectionNode(keyPath, sec.title, depth, accent, null);

        int idx = 0;
        for (CustomMenuLayout.ExplicitItem item : sec.items) {
            String childKey = keyPath + "\u001F" + (idx++);
            if (item instanceof CustomMenuLayout.SubsectionRef sub) {
                SettingTreeBuilder.SectionNode childNode = buildExplicitSubNode(
                    sub.section(), ruleByRef, childKey, depth + 1, accent, sectionEntriesOut
                );
                if (childNode != null && childNode.totalSettings() > 0) {
                    node.addOrderedChild(childNode);
                }
            } else if (item instanceof CustomMenuLayout.ModuleRef ref) {
                CompiledModuleRule rule = ruleByRef.get(ref);
                if (rule == null || rule.matchedEntries.isEmpty()) continue;
                sectionEntriesOut.addAll(rule.matchedEntries);

                if (shouldUnwrapInline(rule)) {
                    for (SettingEntry e : rule.matchedEntries) {
                        node.addOrderedEntry(e);
                    }
                } else {
                    for (SettingTreeBuilder.SectionNode mNode : buildModuleRefNodes(rule, childKey, depth + 1)) {
                        node.addOrderedChild(mNode);
                    }
                }
            }
        }

        recomputeTotal(node);
        return node;
    }

    private static boolean shouldUnwrapInline(CompiledModuleRule rule) {
        if (rule.ref.customLabel() != null && !rule.ref.customLabel().isBlank()) {
            return false;
        }
        if (rule.unwrapInline) {
            return true;
        }
        return rule.matchedEntries.size() == 1 && isExactLeafMatch(rule, rule.matchedEntries.getFirst());
    }

    private static List<SettingTreeBuilder.SectionNode> buildModuleRefNodes(
        CompiledModuleRule rule,
        String keyPrefix,
        int depth
    ) {
        Map<String, List<SettingEntry>> byModule = new LinkedHashMap<>();
        for (SettingEntry e : rule.matchedEntries) {
            byModule.computeIfAbsent(e.modulePath(), k -> new ArrayList<>()).add(e);
        }

        String customLabel = rule.ref.customLabel();
        if (byModule.size() == 1) {
            Map.Entry<String, List<SettingEntry>> only = byModule.entrySet().iterator().next();
            List<SettingEntry> entries = only.getValue();
            SettingEntry first = entries.getFirst();
            String title = (customLabel != null && !customLabel.isBlank())
                ? customLabel
                : readableModuleTitle(first);
            String badge = ModCatalog.shortLabel(first.modId(), first.modName());
            SettingTreeBuilder.SectionNode node = new SettingTreeBuilder.SectionNode(
                keyPrefix, title, depth, first.modAccentColor(), badge
            );
            node.setModulePath(only.getKey());
            node.entries().addAll(entries);
            recomputeTotal(node);
            return List.of(node);
        }

        if (customLabel != null && !customLabel.isBlank()) {
            SettingEntry first = rule.matchedEntries.getFirst();
            boolean singleMod = rule.matchedEntries.stream().allMatch(e -> e.modId().equals(first.modId()));
            String badge = singleMod ? ModCatalog.shortLabel(first.modId(), first.modName()) : null;
            int accent = singleMod ? first.modAccentColor() : SkyHubTheme.ACCENT_CYAN;
            SettingTreeBuilder.SectionNode wrapper = new SettingTreeBuilder.SectionNode(
                keyPrefix, customLabel, depth, accent, badge
            );
            wrapper.setModulePath(rule.normalizedPattern);

            int subIdx = 0;
            for (Map.Entry<String, List<SettingEntry>> me : byModule.entrySet()) {
                List<SettingEntry> entries = me.getValue();
                SettingEntry f = entries.getFirst();
                String childBadge = singleMod ? null : ModCatalog.shortLabel(f.modId(), f.modName());
                SettingTreeBuilder.SectionNode child = new SettingTreeBuilder.SectionNode(
                    keyPrefix + "\u001F" + (subIdx++),
                    readableModuleTitle(f),
                    depth + 1,
                    f.modAccentColor(),
                    childBadge
                );
                child.setModulePath(me.getKey());
                child.entries().addAll(entries);
                recomputeTotal(child);
                wrapper.children().put(child.key(), child);
            }
            recomputeTotal(wrapper);
            return List.of(wrapper);
        }

        List<SettingTreeBuilder.SectionNode> out = new ArrayList<>(byModule.size());
        int subIdx = 0;
        for (Map.Entry<String, List<SettingEntry>> me : byModule.entrySet()) {
            List<SettingEntry> entries = me.getValue();
            SettingEntry f = entries.getFirst();
            String badge = ModCatalog.shortLabel(f.modId(), f.modName());
            SettingTreeBuilder.SectionNode node = new SettingTreeBuilder.SectionNode(
                keyPrefix + "_" + (subIdx++),
                readableModuleTitle(f),
                depth,
                f.modAccentColor(),
                badge
            );
            node.setModulePath(me.getKey());
            node.entries().addAll(entries);
            recomputeTotal(node);
            out.add(node);
        }
        return out;
    }

    private static boolean isExactLeafMatch(CompiledModuleRule rule, SettingEntry entry) {
        if (rule.hasWildcard) return false;
        String[] setSegs = normalizePathSegments(entry.settingPath());
        return rule.normalizedSegments.length == setSegs.length
            && segmentsPrefixMatch(rule.normalizedSegments, setSegs);
    }

    private static String readableModuleTitle(SettingEntry entry) {
        String ctx = entry.leafContext();
        if (!ctx.isBlank()) {
            return ctx;
        }
        if (entry.category() != null && !entry.category().isBlank()) {
            return entry.category().trim();
        }
        return entry.modName();
    }

    private static List<SettingTreeBuilder.NoticeEntry> collectAdapterNotices(List<ModEntry> mods) {
        List<SettingTreeBuilder.NoticeEntry> notices = new ArrayList<>();
        for (ModEntry mod : mods) {
            if (mod.hasAdapterFailure()) {
                boolean degraded = mod.health() == AdapterHealth.DEGRADED;
                String title = mod.displayName() + (degraded ? " \u2014 Adapter Degraded" : " \u2014 Adapter Failed");
                String detail = !mod.adapterErrors().isEmpty()
                    ? String.join("; ", mod.adapterErrors())
                    : mod.statusDetail();
                notices.add(new SettingTreeBuilder.NoticeEntry(
                    "adapter_err:" + mod.modId(),
                    title,
                    detail,
                    mod.shortLabel(),
                    degraded ? SkyHubTheme.ACCENT_AMBER : SkyHubTheme.ACCENT_RED,
                    mod.hasNativeMenu() ? "Native Menu \u2197" : null,
                    null,
                    mod.hasNativeMenu() ? mod.modId() : null
                ));
            } else if (mod.health() == AdapterHealth.FALLBACK_ONLY
                && mod.settingCount() == 0 && mod.hasNativeMenu()) {
                notices.add(new SettingTreeBuilder.NoticeEntry(
                    "adapter_fallback:" + mod.modId(),
                    mod.displayName() + " \u2014 Fallback Only",
                    "No deep config adapter loaded (" + mod.statusDetail() + ")",
                    mod.shortLabel(),
                    SkyHubTheme.ACCENT_AMBER,
                    "Native Menu \u2197",
                    null,
                    mod.modId()
                ));
            }
        }
        return notices;
    }

    private static String buildWarningsSubtitle(int adapterIssues, int stalePaths, int unplacedModules) {
        List<String> parts = new ArrayList<>(3);
        if (adapterIssues > 0) {
            parts.add(adapterIssues + (adapterIssues == 1 ? " adapter issue" : " adapter issues"));
        }
        if (stalePaths > 0) {
            parts.add(stalePaths + (stalePaths == 1 ? " unmatched path" : " unmatched paths"));
        }
        if (unplacedModules > 0) {
            parts.add(unplacedModules + (unplacedModules == 1 ? " unplaced module" : " unplaced modules"));
        }
        return String.join(" \u00B7 ", parts);
    }

    private static int resolveExplicitSectionColor(CustomMenuLayout.ExplicitSection sec, int index) {
        if (sec.color != null && !sec.color.isBlank()) {
            return CustomMenuLayout.parseColor(sec.color, SkyHubTheme.ACCENT_CYAN);
        }
        String normTitle = normalizeSegment(sec.title);
        for (FeatureCategory cat : FeatureCategory.values()) {
            String catName = normalizeSegment(cat.name());
            String catDisplay = normalizeSegment(cat.displayName());
            if (normTitle.equals(catName) || normTitle.equals(catDisplay)
                || (catDisplay.startsWith(normTitle) && normTitle.length() >= 4)) {
                return cat.accentColor();
            }
        }
        return AUTO_SECTION_COLORS[Math.floorMod(index, AUTO_SECTION_COLORS.length)];
    }

    private static int recomputeTotal(SettingTreeBuilder.SectionNode node) {
        int sum = node.entries().size() + node.notices().size();
        for (SettingTreeBuilder.SectionNode child : node.children().values()) {
            sum += recomputeTotal(child);
        }
        node.setTotalSettings(sum);
        return sum;
    }

    public static int matchPathSpecificity(String rawPattern, SettingEntry entry) {
        if (rawPattern == null || rawPattern.isBlank() || entry == null) return -1;
        String trimmed = rawPattern.trim();
        String effective = isUnwrapWildcard(trimmed) ? stripTrailingDotStar(trimmed) : trimmed;
        return matchPathSpecificity(
            trimmed,
            normalizePathSegments(effective),
            trimmed.contains("*"),
            entry,
            normalizePathSegments(entry.settingPath()),
            normalizePathSegments(entry.modulePath())
        );
    }

    private static int matchPathSpecificity(
        String rawPattern,
        String[] patSegs,
        boolean hasWildcard,
        SettingEntry entry,
        String[] setSegs,
        String[] modSegs
    ) {
        if (rawPattern.isEmpty()) return -1;

        if (hasWildcard) {
            if (isUnwrapWildcard(rawPattern)) {
                String prefix = stripTrailingDotStar(rawPattern);
                if (!prefix.contains("*") && patSegs.length > 0 && segmentsPrefixMatch(patSegs, setSegs)) {
                    return patSegs.length * 100 + 20;
                }
            }

            if (globMatch(rawPattern, entry.settingPath())
                || globMatch(rawPattern, entry.modulePath())
                || globMatch(stripSeparatorsPreserveDotsAndStars(rawPattern), stripSeparatorsPreserveDotsAndStars(entry.settingPath()))
                || globMatch(stripSeparatorsPreserveDotsAndStars(rawPattern), stripSeparatorsPreserveDotsAndStars(entry.modulePath()))
                || globMatch(rawPattern, entry.id())) {
                return computeWildcardSpecificity(rawPattern);
            }
            return -1;
        }

        if (patSegs.length > 0 && segmentsPrefixMatch(patSegs, setSegs)) {
            if (patSegs.length == setSegs.length) {
                return patSegs.length * 100 + 50;
            }
            if (patSegs.length == modSegs.length) {
                return patSegs.length * 100 + 25;
            }
            return patSegs.length * 100;
        }

        if (rawPattern.equalsIgnoreCase(entry.id())) {
            return 10000;
        }
        return -1;
    }

    private static int computeWildcardSpecificity(String rawPattern) {
        String[] parts = rawPattern.split("\\.");
        int fixedSegments = 0;
        int partialLiteralChars = 0;
        for (String p : parts) {
            String trimmed = p.trim();
            if (trimmed.isEmpty()) continue;
            if (!trimmed.contains("*")) {
                fixedSegments++;
            } else {
                for (int i = 0; i < trimmed.length(); i++) {
                    if (Character.isLetterOrDigit(trimmed.charAt(i))) {
                        partialLiteralChars++;
                    }
                }
            }
        }
        return Math.max(1, fixedSegments * 100 + partialLiteralChars);
    }

    private static boolean firstRawSegmentContainsWildcard(String rawPattern) {
        int dot = rawPattern.indexOf('.');
        String first = dot >= 0 ? rawPattern.substring(0, dot) : rawPattern;
        return first.contains("*");
    }

    private static boolean segmentsPrefixMatch(String[] prefix, String[] target) {
        if (prefix.length > target.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if (!prefix[i].equals(target[i])) return false;
        }
        return true;
    }

    private static String[] normalizePathSegments(String path) {
        if (path == null || path.isBlank()) return new String[0];
        String[] raw = path.split("\\.");
        List<String> out = new ArrayList<>(raw.length);
        for (String seg : raw) {
            String n = normalizeSegment(seg);
            if (!n.isEmpty()) out.add(n);
        }
        return out.toArray(new String[0]);
    }

    private static String normalizeSegment(String raw) {
        if (raw == null || raw.isBlank()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    private static String stripSeparatorsPreserveDotsAndStars(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '.' || c == '*') {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    public static boolean globMatch(String pattern, String value) {
        if (pattern == null || value == null || pattern.isBlank()) return false;
        if (!pattern.contains("*")) {
            return pattern.equalsIgnoreCase(value);
        }
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '*') {
                regex.append(".*");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        regex.append("$");
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE).matcher(value).matches();
    }
}
