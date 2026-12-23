package dev.skyhub.model;

import dev.skyhub.config.CustomMenuManager;
import dev.uniconfig.api.ConfigModule;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingText;
import dev.uniconfig.api.SettingType;

import java.util.ArrayList;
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
        List<SettingEntry> safeSettings = settings != null ? List.copyOf(settings) : List.of();
        List<HudWidget> safeHuds = availableHuds != null ? availableHuds : List.of();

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
            modId, resolvedTitle, modulePath, safeSettings, safeHuds, explicitHudPatterns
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

        Map<String, HudWidget> matched = new LinkedHashMap<>();

        if (explicitHudPatterns != null && !explicitHudPatterns.isEmpty()) {
            for (String pattern : explicitHudPatterns) {
                if (pattern == null || pattern.isBlank()) continue;
                for (HudWidget w : candidates) {
                    if (matchesHudPattern(pattern, w)) {
                        matched.putIfAbsent(w.id(), w);
                    }
                }
            }
            return List.copyOf(matched.values());
        }

        Set<String> moduleModIds = new HashSet<>();
        Set<String> normModulePaths = new HashSet<>();
        Set<String> settingTagPrefixes = new HashSet<>();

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
        Set<String> tailNames = new HashSet<>();
        if (!normTitle.isEmpty()) {
            tailNames.add(normTitle);
        }
        if (modulePath != null && !modulePath.isBlank()) {
            String tail = lastSegment(modulePath);
            String normTail = SettingText.normalizeForMatch(tail.replace('_', ' '));
            if (!normTail.isEmpty()) {
                tailNames.add(normTail);
            }
        }

        for (HudWidget w : candidates) {
            if (!moduleModIds.isEmpty() && !moduleModIds.contains(w.modId())) {
                continue;
            }

            if (!w.modulePath().isBlank()) {
                String normWidgetPath = normalizePath(w.modulePath());
                if (normModulePaths.contains(normWidgetPath) || settingTagPrefixes.contains(normWidgetPath)) {
                    matched.putIfAbsent(w.id(), w);
                    continue;
                }
            }

            if (matchesByHeuristic(w, tailNames)) {
                matched.putIfAbsent(w.id(), w);
            }
        }

        return List.copyOf(matched.values());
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

        List<ConfigModule> out = new ArrayList<>(byPath.size());
        for (Map.Entry<String, List<SettingEntry>> me : byPath.entrySet()) {
            String path = me.getKey();
            List<SettingEntry> group = me.getValue();
            String title = readableModuleTitle(group.getFirst());
            out.add(buildModule(path, title, "", path, group, hudWidgets, List.of(), null));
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
        String[] parts = path.split("\\.");
        List<String> out = new ArrayList<>(parts.length);
        for (String p : parts) {
            StringBuilder sb = new StringBuilder(p.length());
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (Character.isLetterOrDigit(c)) {
                    sb.append(Character.toLowerCase(c));
                }
            }
            if (!sb.isEmpty()) out.add(sb.toString());
        }
        return String.join(".", out);
    }

    private static String lastSegment(String path) {
        int dot = path.lastIndexOf('.');
        return dot >= 0 ? path.substring(dot + 1) : path;
    }
}
