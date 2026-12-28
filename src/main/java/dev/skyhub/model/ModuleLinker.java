package dev.skyhub.model;

import dev.skyhub.config.CustomMenuManager;
import dev.uniconfig.api.ConfigModule;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingText;
import dev.uniconfig.api.SettingType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Synthesizes cohesive {@link ConfigModule} instances from settings and links them
 * bidirectionally with their corresponding {@link HudWidget} elements.
 */
public final class ModuleLinker {
    private static final Set<String> GENERIC_TOGGLE_NAMES = Set.of(
        "enabled", "enable", "toggle", "active", "enabled/disabled"
    );

    private static final Set<String> GENERIC_HUD_CATEGORIES = Set.of(
        "hud", "hud widget", "overlay", "general", "widgets", "modules"
    );

    private static final Pattern HUD_SUFFIX = Pattern.compile(
        "(?i)(?:\\s*[\u2014-]\\s*position|\\s+(?:position|hud|overlay|widget|display))+$"
    );

    private ModuleLinker() {}

    /**
     * Precomputed index over a {@link HudWidget} list so linking hundreds of modules
     * does O(1) map lookups instead of O(M * H) regex scans.
     */
    public static final class HudIndex {
        public static final HudIndex EMPTY = new HudIndex(List.of());

        private record IndexedHud(
            int order,
            HudWidget widget,
            String modId,
            String normModulePath,
            String normRawName,
            String modScoped
        ) {}

        private final List<IndexedHud> all;
        private final Map<String, List<IndexedHud>> byNormPath;
        private final Map<String, List<IndexedHud>> byHeuristicKey;

        private HudIndex(List<HudWidget> widgets) {
            if (widgets == null || widgets.isEmpty()) {
                this.all = List.of();
                this.byNormPath = Map.of();
                this.byHeuristicKey = Map.of();
                return;
            }
            List<IndexedHud> entries = new ArrayList<>(widgets.size());
            Map<String, List<IndexedHud>> pathMap = new HashMap<>(widgets.size());
            Map<String, List<IndexedHud>> keyMap = new HashMap<>(widgets.size() * 2);

            for (int i = 0; i < widgets.size(); i++) {
                HudWidget w = widgets.get(i);
                String normPath = w.modulePath().isBlank() ? "" : normalizePath(w.modulePath());
                String rawName = w.name() != null ? w.name().trim() : "";
                String normRawName = SettingText.normalizeForMatch(rawName);
                String modScoped = w.modId() + ":" + w.name();
                IndexedHud entry = new IndexedHud(i, w, w.modId(), normPath, normRawName, modScoped);
                entries.add(entry);

                if (!normPath.isEmpty()) {
                    pathMap.computeIfAbsent(normPath, k -> new ArrayList<>(2)).add(entry);
                }

                String cleanedName = HUD_SUFFIX.matcher(rawName).replaceAll("").trim();
                String normWidgetName = SettingText.normalizeForMatch(cleanedName);
                if (normWidgetName.length() >= 3) {
                    keyMap.computeIfAbsent(normWidgetName, k -> new ArrayList<>(2)).add(entry);
                }
                int dashIdx = rawName.indexOf('\u2014');
                if (dashIdx > 0) {
                    String prefix = SettingText.normalizeForMatch(rawName.substring(0, dashIdx));
                    if (prefix.length() >= 3 && !prefix.equals(normWidgetName)) {
                        keyMap.computeIfAbsent(prefix, k -> new ArrayList<>(2)).add(entry);
                    }
                }
                String normCategory = SettingText.normalizeForMatch(w.category());
                if (normCategory.length() >= 3
                    && !GENERIC_HUD_CATEGORIES.contains(normCategory)
                    && !normCategory.equals(normWidgetName)) {
                    keyMap.computeIfAbsent(normCategory, k -> new ArrayList<>(2)).add(entry);
                }
            }
            this.all = List.copyOf(entries);
            this.byNormPath = pathMap;
            this.byHeuristicKey = keyMap;
        }

        public static HudIndex of(List<HudWidget> widgets) {
            return (widgets == null || widgets.isEmpty()) ? EMPTY : new HudIndex(widgets);
        }

        public boolean isEmpty() {
            return all.isEmpty();
        }
    }

    public static ConfigModule buildModule(
        String id,
        String title,
        String explicitDescription,
        String modulePath,
        List<SettingEntry> settings,
        List<HudWidget> availableHuds,
        List<String> explicitHudPatterns,
        String explicitTogglePath
    ) {
        return buildModule(
            id, title, explicitDescription, modulePath, settings,
            HudIndex.of(availableHuds), explicitHudPatterns, explicitTogglePath
        );
    }

    public static ConfigModule buildModule(
        String id,
        String title,
        String explicitDescription,
        String modulePath,
        List<SettingEntry> settings,
        HudIndex hudIndex,
        List<String> explicitHudPatterns,
        String explicitTogglePath
    ) {
        List<SettingEntry> safeSettings = settings != null ? List.copyOf(settings) : List.of();
        HudIndex safeIndex = hudIndex != null ? hudIndex : HudIndex.EMPTY;

        String modId = "";
        String modName = "";
        if (!safeSettings.isEmpty()) {
            SettingEntry first = safeSettings.getFirst();
            boolean singleMod = safeSettings.stream().allMatch(e -> first.modId().equals(e.modId()));
            if (singleMod) {
                modId = first.modId();
                modName = first.modName();
            } else {
                modName = "Multiple Mods";
            }
        }

        String resolvedTitle = (title != null && !title.isBlank())
            ? title.trim()
            : (!safeSettings.isEmpty() ? readableModuleTitle(safeSettings.getFirst()) : id);

        SettingEntry primaryToggle = findPrimaryToggle(safeSettings, resolvedTitle, explicitTogglePath);
        String description = inferDescription(safeSettings, primaryToggle, explicitDescription);
        List<HudWidget> linkedHuds = linkWidgets(
            modId, resolvedTitle, modulePath, safeSettings, safeIndex, explicitHudPatterns
        );

        if (modId.isEmpty() && !linkedHuds.isEmpty()) {
            HudWidget firstHud = linkedHuds.getFirst();
            boolean singleHudMod = linkedHuds.stream().allMatch(w -> firstHud.modId().equals(w.modId()));
            if (singleHudMod) {
                modId = firstHud.modId();
                modName = firstHud.modName();
            }
        }

        return ConfigModule.builder()
            .id(id != null && !id.isBlank() ? id : (modulePath != null ? modulePath : resolvedTitle))
            .title(resolvedTitle)
            .description(description)
            .modId(modId)
            .modName(modName)
            .modulePath(modulePath != null ? modulePath : "")
            .primaryToggle(primaryToggle)
            .settings(safeSettings)
            .hudWidgets(linkedHuds)
            .build();
    }

    public static SettingEntry findPrimaryToggle(
        List<SettingEntry> entries,
        String moduleTitle,
        String explicitTogglePath
    ) {
        if (entries == null || entries.isEmpty()) return null;

        if (explicitTogglePath != null && !explicitTogglePath.isBlank()) {
            String target = explicitTogglePath.trim();
            SettingEntry best = null;
            int bestScore = -1;
            for (SettingEntry e : entries) {
                if (e.type() != SettingType.BOOLEAN) continue;
                if (e.id().equalsIgnoreCase(target) || e.settingPath().equalsIgnoreCase(target)) {
                    return e;
                }
                int score = CustomMenuManager.matchPathSpecificity(target, e);
                if (score > bestScore) {
                    bestScore = score;
                    best = e;
                }
            }
            if (best != null) return best;
        }

        String normTitle = SettingText.normalizeForMatch(moduleTitle);
        SettingEntry exactEnable = null;
        SettingEntry titleMatch = null;

        for (SettingEntry e : entries) {
            if (e.type() != SettingType.BOOLEAN) continue;
            String rawName = e.name().trim();
            String lower = rawName.toLowerCase(Locale.ROOT);
            if (lower.endsWith("(module)")) {
                return e;
            }
            if (exactEnable == null && GENERIC_TOGGLE_NAMES.contains(lower)) {
                exactEnable = e;
            }
            if (titleMatch == null && !normTitle.isEmpty()) {
                String normName = SettingText.normalizeForMatch(rawName);
                if (normName.equals(normTitle)
                    || normName.equals("enable " + normTitle)
                    || normName.equals("show " + normTitle)
                    || normName.equals(normTitle + " enabled")) {
                    titleMatch = e;
                }
            }
        }

        return exactEnable != null ? exactEnable : titleMatch;
    }

    public static String inferDescription(
        List<SettingEntry> entries,
        SettingEntry primaryToggle,
        String explicitDescription
    ) {
        if (explicitDescription != null && !explicitDescription.isBlank()) {
            return explicitDescription.trim();
        }
        if (primaryToggle != null && !primaryToggle.description().isBlank()) {
            return primaryToggle.description();
        }
        if (entries != null && entries.size() == 1 && !entries.getFirst().description().isBlank()) {
            return entries.getFirst().description();
        }
        return "";
    }

    public static List<HudWidget> linkWidgets(
        String modId,
        String moduleTitle,
        String modulePath,
        List<SettingEntry> entries,
        List<HudWidget> candidates,
        List<String> explicitHudPatterns
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        return linkWidgets(modId, moduleTitle, modulePath, entries, HudIndex.of(candidates), explicitHudPatterns);
    }

    public static List<HudWidget> linkWidgets(
        String modId,
        String moduleTitle,
        String modulePath,
        List<SettingEntry> entries,
        HudIndex hudIndex,
        List<String> explicitHudPatterns
    ) {
        if (hudIndex == null || hudIndex.isEmpty()) {
            return List.of();
        }

        if (explicitHudPatterns != null && !explicitHudPatterns.isEmpty()) {
            Map<String, HudWidget> matched = new LinkedHashMap<>();
            for (String rawPattern : explicitHudPatterns) {
                if (rawPattern == null || rawPattern.isBlank()) continue;
                String pattern = rawPattern.trim();
                String normPatPath = normalizePath(pattern);
                String normPatName = SettingText.normalizeForMatch(pattern);
                Pattern glob = pattern.contains("*") ? CustomMenuManager.compileGlob(pattern) : null;
                for (HudIndex.IndexedHud ih : hudIndex.all) {
                    HudWidget w = ih.widget();
                    if (pattern.equalsIgnoreCase(w.id())
                        || (!ih.normModulePath().isEmpty() && normPatPath.equals(ih.normModulePath()))
                        || pattern.equalsIgnoreCase(w.name())
                        || normPatName.equals(ih.normRawName())
                        || (glob != null && (glob.matcher(w.id()).matches()
                            || (!w.modulePath().isBlank() && glob.matcher(w.modulePath()).matches())
                            || glob.matcher(w.name()).matches()
                            || glob.matcher(ih.modScoped()).matches()))) {
                        matched.putIfAbsent(w.id(), w);
                    }
                }
            }
            return List.copyOf(matched.values());
        }

        Set<String> moduleModIds = new HashSet<>(2);
        Set<String> normModulePaths = new HashSet<>(4);
        Set<String> settingTagPrefixes = new HashSet<>(4);

        if (modId != null && !modId.isBlank()) {
            moduleModIds.add(modId);
        }
        if (modulePath != null && !modulePath.isBlank()) {
            normModulePaths.add(normalizePath(modulePath));
        }
        if (entries != null) {
            for (SettingEntry e : entries) {
                moduleModIds.add(e.modId());
                if (!e.modulePath().isBlank()) {
                    normModulePaths.add(normalizePath(e.modulePath()));
                }
                for (String tag : e.searchTags()) {
                    if (tag != null && tag.contains(".")) {
                        int lastDot = tag.lastIndexOf('.');
                        if (lastDot > 0) {
                            settingTagPrefixes.add(normalizePath(e.modId() + "." + tag.substring(0, lastDot)));
                        }
                    }
                }
            }
        }

        String normTitle = SettingText.normalizeForMatch(moduleTitle);
        Set<String> tailNames = new HashSet<>(2);
        if (normTitle.length() >= 3) {
            tailNames.add(normTitle);
        }
        if (modulePath != null && !modulePath.isBlank()) {
            String tail = lastSegment(modulePath);
            String normTail = SettingText.normalizeForMatch(tail.replace('_', ' '));
            if (normTail.length() >= 3) {
                tailNames.add(normTail);
            }
        }

        List<HudIndex.IndexedHud> hits = null;
        for (String p : normModulePaths) {
            List<HudIndex.IndexedHud> bucket = hudIndex.byNormPath.get(p);
            if (bucket != null) hits = collectMatchingHuds(bucket, moduleModIds, hits);
        }
        for (String p : settingTagPrefixes) {
            List<HudIndex.IndexedHud> bucket = hudIndex.byNormPath.get(p);
            if (bucket != null) hits = collectMatchingHuds(bucket, moduleModIds, hits);
        }
        for (String key : tailNames) {
            List<HudIndex.IndexedHud> bucket = hudIndex.byHeuristicKey.get(key);
            if (bucket != null) hits = collectMatchingHuds(bucket, moduleModIds, hits);
        }

        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        if (hits.size() == 1) {
            return List.of(hits.getFirst().widget());
        }
        hits.sort(Comparator.comparingInt(HudIndex.IndexedHud::order));
        Map<String, HudWidget> matched = new LinkedHashMap<>(hits.size());
        for (HudIndex.IndexedHud ih : hits) {
            matched.putIfAbsent(ih.widget().id(), ih.widget());
        }
        return List.copyOf(matched.values());
    }

    private static List<HudIndex.IndexedHud> collectMatchingHuds(
        List<HudIndex.IndexedHud> bucket,
        Set<String> moduleModIds,
        List<HudIndex.IndexedHud> hits
    ) {
        for (HudIndex.IndexedHud ih : bucket) {
            if (!moduleModIds.isEmpty() && !moduleModIds.contains(ih.modId())) {
                continue;
            }
            if (hits == null) hits = new ArrayList<>(4);
            hits.add(ih);
        }
        return hits;
    }

    public static boolean matchesHudPattern(String rawPattern, HudWidget widget) {
        if (rawPattern == null || rawPattern.isBlank() || widget == null) return false;
        String pattern = rawPattern.trim();
        if (pattern.equalsIgnoreCase(widget.id())) return true;
        if (!widget.modulePath().isBlank() && normalizePath(pattern).equals(normalizePath(widget.modulePath()))) {
            return true;
        }
        if (pattern.equalsIgnoreCase(widget.name())) return true;
        if (SettingText.normalizeForMatch(pattern).equals(SettingText.normalizeForMatch(widget.name()))) {
            return true;
        }
        String modScoped = widget.modId() + ":" + widget.name();
        if (pattern.contains("*")) {
            return CustomMenuManager.globMatch(pattern, widget.id())
                || (!widget.modulePath().isBlank() && CustomMenuManager.globMatch(pattern, widget.modulePath()))
                || CustomMenuManager.globMatch(pattern, widget.name())
                || CustomMenuManager.globMatch(pattern, modScoped);
        }
        return false;
    }

    private static boolean matchesByHeuristic(HudWidget widget, Set<String> moduleNames) {
        if (moduleNames.isEmpty()) return false;

        String rawName = widget.name() != null ? widget.name().trim() : "";
        String cleanedName = HUD_SUFFIX.matcher(rawName).replaceAll("").trim();
        String normWidgetName = SettingText.normalizeForMatch(cleanedName);
        String normCategory = SettingText.normalizeForMatch(widget.category());

        for (String candidate : moduleNames) {
            if (candidate.length() < 3) continue;
            if (!normWidgetName.isEmpty() && normWidgetName.equals(candidate)) {
                return true;
            }
            // Match "Module Name — Sub Hud" prefix pattern (e.g. Odin & SkyHanni)
            int dashIdx = rawName.indexOf('\u2014');
            if (dashIdx > 0) {
                String prefix = SettingText.normalizeForMatch(rawName.substring(0, dashIdx));
                if (prefix.equals(candidate)) {
                    return true;
                }
            }
            if (!normCategory.isEmpty()
                && !GENERIC_HUD_CATEGORIES.contains(normCategory)
                && normCategory.equals(candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Synthesizes one {@link ConfigModule} per distinct canonical {@code modulePath}
     * from a flat list of settings and links matching HUD widgets.
     */
    public static List<ConfigModule> synthesizeModules(
        List<SettingEntry> settings,
        List<HudWidget> hudWidgets
    ) {
        if (settings == null || settings.isEmpty()) {
            return List.of();
        }
        Map<String, List<SettingEntry>> byPath = new LinkedHashMap<>();
        for (SettingEntry s : settings) {
            byPath.computeIfAbsent(s.modulePath(), k -> new ArrayList<>()).add(s);
        }

        HudIndex hudIndex = HudIndex.of(hudWidgets);
        List<ConfigModule> out = new ArrayList<>(byPath.size());
        for (Map.Entry<String, List<SettingEntry>> me : byPath.entrySet()) {
            String path = me.getKey();
            List<SettingEntry> group = me.getValue();
            String title = readableModuleTitle(group.getFirst());
            out.add(buildModule(path, title, "", path, group, hudIndex, List.of(), null));
        }
        return List.copyOf(out);
    }

    /**
     * Builds a reverse lookup from {@link HudWidget#id()} to its owning {@link ConfigModule}.
     */
    public static Map<String, ConfigModule> indexByHudId(List<ConfigModule> modules) {
        if (modules == null || modules.isEmpty()) return Map.of();
        Map<String, ConfigModule> map = new LinkedHashMap<>();
        for (ConfigModule module : modules) {
            for (HudWidget widget : module.hudWidgets()) {
                map.putIfAbsent(widget.id(), module);
            }
        }
        return Map.copyOf(map);
    }

    public static String readableModuleTitle(SettingEntry entry) {
        if (entry == null) return "Module";
        String ctx = entry.leafContext();
        if (!ctx.isBlank()) {
            return ctx;
        }
        if (entry.category() != null && !entry.category().isBlank()) {
            return entry.category().trim();
        }
        return entry.modName();
    }

    private static String normalizePath(String path) {
        if (path == null || path.isBlank()) return "";
        int len = path.length();
        StringBuilder out = new StringBuilder(len);
        boolean segmentHasChar = false;
        for (int i = 0; i < len; i++) {
            char c = path.charAt(i);
            if (c == '.') {
                if (segmentHasChar) {
                    out.append('.');
                    segmentHasChar = false;
                }
            } else if (Character.isLetterOrDigit(c)) {
                out.append(Character.toLowerCase(c));
                segmentHasChar = true;
            }
        }
        if (!out.isEmpty() && out.charAt(out.length() - 1) == '.') {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    private static String lastSegment(String path) {
        int dot = path.lastIndexOf('.');
        return dot >= 0 ? path.substring(dot + 1) : path;
    }
}
