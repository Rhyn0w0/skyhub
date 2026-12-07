package dev.skyhub.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import dev.skyhub.SkyHubClient;
import dev.skyhub.model.FeatureCategory;
import dev.skyhub.model.ModCatalog;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Discovers, validates, and evaluates user-customized JSON menu layouts from
 * {@code config/skyhub/menus/*.json}. Supports lenient JSON (comments + trailing commas)
 * and writes a ready-to-edit {@code default-by-type.json} template on first run.
 */
public final class CustomMenuManager {
    public static final String DEFAULT_TEMPLATE_FILE = "default-by-type.json";
    private static final String BUNDLED_DEFAULT_RESOURCE = "/assets/skyhub/menus/default-by-type.json";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final CustomMenuManager INSTANCE = new CustomMenuManager();
    private static volatile CustomMenuLayout cachedDefaultByType = null;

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
        List<SettingTreeBuilder.SectionNode> roots
    ) {}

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
            ensureDefaultTemplate(dir);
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
                    CustomMenuLayout layout = parseLenient(raw);
                    if (layout != null && layout.sections != null && !layout.sections.isEmpty()) {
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
        return GSON.fromJson(reader, CustomMenuLayout.class);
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
                i++; // skip closing '/'
            } else {
                noComments.append(c);
            }
        }

        // Remove trailing commas before '}' or ']' outside strings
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
                    continue; // drop trailing comma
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

    private void ensureDefaultTemplate(Path dir) {
        Path target = dir.resolve(DEFAULT_TEMPLATE_FILE);
        if (Files.exists(target)) return;
        try {
            Files.writeString(target, buildDefaultTemplateJson());
        } catch (IOException t) {
            SkyHubClient.LOGGER.warn("[SkyHub] Could not write default menu template: {}", t.toString());
        }
    }

    public static CustomMenuLayout defaultByTypeLayout() {
        CustomMenuLayout cached = cachedDefaultByType;
        if (cached != null) return cached;
        CustomMenuLayout parsed = parseLenient(buildDefaultTemplateJson());
        if (parsed != null && parsed.sections != null && !parsed.sections.isEmpty()) {
            cachedDefaultByType = parsed;
            return parsed;
        }
        return buildFallbackByTypeLayout();
    }

    public static String buildDefaultTemplateJson() {
        try (InputStream in = CustomMenuManager.class.getResourceAsStream(BUNDLED_DEFAULT_RESOURCE)) {
            if (in != null) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
        }
        StringBuilder sb = new StringBuilder();
        sb.append("// SkyHub Custom Menu Layout Template (lenient JSON: comments & trailing commas supported)\n");
        sb.append(GSON.toJson(buildFallbackByTypeLayout())).append('\n');
        return sb.toString();
    }

    private static CustomMenuLayout buildFallbackByTypeLayout() {
        CustomMenuLayout layout = new CustomMenuLayout();
        layout.name = "Default By Feature";
        layout.description = "Built-in feature-grouped layout";
        layout.catchAllSectionId = "general";

        for (FeatureCategory cat : FeatureCategory.values()) {
            CustomMenuLayout.MenuSection sec = new CustomMenuLayout.MenuSection();
            sec.id = cat.name().toLowerCase(Locale.ROOT);
            sec.title = cat.displayName();
            sec.color = String.format(Locale.ROOT, "#%06X", cat.accentColor() & 0xFFFFFF);
            sec.dividerAfter = (cat == FeatureCategory.MOD_SETTINGS);
            sec.autoGroupByMod = true;
            if (cat == FeatureCategory.MOD_SETTINGS) {
                sec.subtitle = "Update streams, backups, debug & pack settings";
            }
            sec.match = new CustomMenuLayout.MatchRule();
            sec.match.featureTypes = List.of(cat.name());
            layout.sections.add(sec);
        }
        return layout;
    }

    /**
     * Evaluates a CustomMenuLayout against a list of scoped SettingEntry items,
     * producing top-level sidebar sections with pre-built recursive collapsible section trees.
     */
    public static List<EvaluatedSection> evaluate(CustomMenuLayout layout, List<SettingEntry> scopedSettings) {
        if (layout == null || layout.sections == null || layout.sections.isEmpty()) {
            return List.of();
        }

        // First pass: assign each setting to the first matching top-level section (skipping catchAll until second pass)
        Map<String, List<SettingEntry>> bucketMap = new LinkedHashMap<>();
        List<String> resolvedIds = new ArrayList<>(layout.sections.size());
        for (int i = 0; i < layout.sections.size(); i++) {
            CustomMenuLayout.MenuSection sec = layout.sections.get(i);
            String id = (sec.id != null && !sec.id.isBlank()) ? sec.id : ("section_" + i);
            resolvedIds.add(id);
            bucketMap.put(id, new ArrayList<>());
        }

        String catchAllId = layout.catchAllSectionId != null ? layout.catchAllSectionId.trim() : "";
        Map<String, FeatureCategory> categoryCache = new LinkedHashMap<>(scopedSettings.size());
        for (SettingEntry entry : scopedSettings) {
            categoryCache.put(entry.id(), FeatureCategory.classify(entry));
        }

        for (SettingEntry entry : scopedSettings) {
            boolean matched = false;
            for (int i = 0; i < layout.sections.size(); i++) {
                String id = resolvedIds.get(i);
                if (!catchAllId.isEmpty() && id.equalsIgnoreCase(catchAllId)) {
                    continue;
                }
                CustomMenuLayout.MenuSection sec = layout.sections.get(i);
                if (matchesSectionTree(sec, entry, categoryCache)) {
                    bucketMap.get(id).add(entry);
                    matched = true;
                    break;
                }
            }
            if (!matched && !catchAllId.isEmpty()) {
                for (int i = 0; i < layout.sections.size(); i++) {
                    String id = resolvedIds.get(i);
                    if (id.equalsIgnoreCase(catchAllId)) {
                        CustomMenuLayout.MenuSection catchSec = layout.sections.get(i);
                        if (!isExcluded(catchSec.match, entry)) {
                            bucketMap.get(id).add(entry);
                        }
                        break;
                    }
                }
            }
        }

        List<EvaluatedSection> result = new ArrayList<>(layout.sections.size());
        for (int i = 0; i < layout.sections.size(); i++) {
            CustomMenuLayout.MenuSection sec = layout.sections.get(i);
            String id = resolvedIds.get(i);
            String title = (sec.title != null && !sec.title.isBlank()) ? sec.title : id;
            String subtitle = sec.subtitle != null ? sec.subtitle : "";
            int accent = CustomMenuLayout.parseColor(sec.color, SkyHubTheme.ACCENT_CYAN);
            List<SettingEntry> entries = bucketMap.getOrDefault(id, List.of());

            List<SettingTreeBuilder.SectionNode> roots = buildSectionTree(sec, entries, categoryCache);
            result.add(new EvaluatedSection(id, title, subtitle, accent, sec.dividerAfter, entries, roots));
        }

        return result;
    }

    private static List<SettingTreeBuilder.SectionNode> buildSectionTree(
        CustomMenuLayout.MenuSection topSection,
        List<SettingEntry> entries,
        Map<String, FeatureCategory> categoryCache
    ) {
        if (entries.isEmpty()) return List.of();

        // If user defined explicit recursive child sections, build those recursively!
        if (topSection.sections != null && !topSection.sections.isEmpty()) {
            List<SettingTreeBuilder.SectionNode> roots = new ArrayList<>();
            Set<String> claimed = new HashSet<>();

            for (int i = 0; i < topSection.sections.size(); i++) {
                CustomMenuLayout.MenuSection child = topSection.sections.get(i);
                SettingTreeBuilder.SectionNode node = buildExplicitNode(child, entries, claimed, "c" + i, 0, categoryCache);
                if (node != null && node.totalSettings() > 0) {
                    roots.add(node);
                }
            }

            // Remaining settings matched by the parent section (not claimed by explicit children)
            List<SettingEntry> remainder = new ArrayList<>();
            for (SettingEntry e : entries) {
                if (!claimed.contains(e.id())) {
                    remainder.add(e);
                }
            }
            if (!remainder.isEmpty()) {
                if (topSection.autoGroupByMod) {
                    FeatureCategory fc = resolveSingleFeatureCategory(topSection.match);
                    roots.addAll(SettingTreeBuilder.buildTree(remainder, true, fc));
                } else {
                    remainder.sort(IDENTICAL_FEATURE_ORDER);
                    int accent = CustomMenuLayout.parseColor(topSection.color, SkyHubTheme.ACCENT_CYAN);
                    SettingTreeBuilder.SectionNode other = new SettingTreeBuilder.SectionNode(
                        "c_other", "Other", 0, accent, null
                    );
                    other.entries().addAll(remainder);
                    recomputeTotal(other);
                    roots.add(other);
                }
            }
            return roots;
        }

        // Otherwise, auto-group into clean recursive collapsible sections using SettingTreeBuilder
        FeatureCategory fc = resolveSingleFeatureCategory(topSection.match);
        return SettingTreeBuilder.buildTree(entries, topSection.autoGroupByMod, fc);
    }

    private static final Comparator<SettingEntry> IDENTICAL_FEATURE_ORDER = Comparator
        .comparing((SettingEntry e) -> e.contextualNameIfAmbiguous().toLowerCase(Locale.ROOT))
        .thenComparingInt(e -> ModCatalog.sortPriority(e.modId()))
        .thenComparing(e -> e.modName().toLowerCase(Locale.ROOT));

    private static SettingTreeBuilder.SectionNode buildExplicitNode(
        CustomMenuLayout.MenuSection sec,
        List<SettingEntry> pool,
        Set<String> claimed,
        String keyPath,
        int depth,
        Map<String, FeatureCategory> categoryCache
    ) {
        String title = (sec.title != null && !sec.title.isBlank()) ? sec.title : "Group";
        int accent = CustomMenuLayout.parseColor(sec.color, SkyHubTheme.ACCENT_CYAN);
        SettingTreeBuilder.SectionNode node = new SettingTreeBuilder.SectionNode(keyPath, title, depth, accent, null);

        List<SettingEntry> matchedHere = new ArrayList<>();
        for (SettingEntry e : pool) {
            if (claimed.contains(e.id())) continue;
            if (matchesSectionTree(sec, e, categoryCache)) {
                matchedHere.add(e);
            }
        }

        if (sec.sections != null && !sec.sections.isEmpty()) {
            for (int i = 0; i < sec.sections.size(); i++) {
                CustomMenuLayout.MenuSection child = sec.sections.get(i);
                SettingTreeBuilder.SectionNode childNode = buildExplicitNode(
                    child, matchedHere, claimed, keyPath + "\u001F" + i, depth + 1, categoryCache
                );
                if (childNode != null && childNode.totalSettings() > 0) {
                    node.children().put(childNode.key(), childNode);
                }
            }
        }

        for (SettingEntry e : matchedHere) {
            if (claimed.add(e.id())) {
                node.entries().add(e);
            }
        }
        node.entries().sort(IDENTICAL_FEATURE_ORDER);

        // Recompute totalSettings cleanly via helper
        recomputeTotal(node);
        return node;
    }

    private static int recomputeTotal(SettingTreeBuilder.SectionNode node) {
        int sum = node.entries().size();
        for (SettingTreeBuilder.SectionNode child : node.children().values()) {
            sum += recomputeTotal(child);
        }
        // Reflectively or via package helper? Better: add setTotalSettings() on SectionNode!
        node.setTotalSettings(sum);
        return sum;
    }

    private static FeatureCategory resolveSingleFeatureCategory(CustomMenuLayout.MatchRule rule) {
        if (rule == null || rule.featureTypes == null || rule.featureTypes.size() != 1) return null;
        try {
            return FeatureCategory.valueOf(rule.featureTypes.getFirst().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public static boolean matchesSectionTree(CustomMenuLayout.MenuSection sec, SettingEntry entry) {
        return matchesSectionTree(sec, entry, null);
    }

    private static boolean matchesSectionTree(
        CustomMenuLayout.MenuSection sec,
        SettingEntry entry,
        Map<String, FeatureCategory> categoryCache
    ) {
        if (sec == null || entry == null) return false;
        if (isExcluded(sec.match, entry)) return false;

        // When a section defines its own positive matchers, it acts as a strict scope gate
        // so child section keywords only partition entries belonging to this section.
        if (sec.match != null && sec.match.hasPositiveMatchers()) {
            return matchesRule(sec.match, entry, categoryCache);
        }
        if (sec.sections != null) {
            for (CustomMenuLayout.MenuSection child : sec.sections) {
                if (matchesSectionTree(child, entry, categoryCache)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isExcluded(CustomMenuLayout.MatchRule rule, SettingEntry entry) {
        if (rule == null) return false;
        if (rule.excludeMods != null) {
            for (String m : rule.excludeMods) {
                if (m != null && m.equalsIgnoreCase(entry.modId())) return true;
            }
        }
        if (rule.excludeIds != null) {
            for (String pat : rule.excludeIds) {
                if (globMatch(pat, entry.id())) return true;
            }
        }
        return false;
    }

    public static boolean matchesRule(CustomMenuLayout.MatchRule rule, SettingEntry entry) {
        return matchesRule(rule, entry, null);
    }

    private static boolean matchesRule(
        CustomMenuLayout.MatchRule rule,
        SettingEntry entry,
        Map<String, FeatureCategory> categoryCache
    ) {
        if (rule == null || !rule.hasPositiveMatchers()) return false;
        if (isExcluded(rule, entry)) return false;

        // Explicit ID / glob match
        if (rule.ids != null) {
            for (String pat : rule.ids) {
                if (globMatch(pat, entry.id())) return true;
            }
        }

        // FeatureCategory match
        if (rule.featureTypes != null && !rule.featureTypes.isEmpty()) {
            FeatureCategory cat = categoryCache != null
                ? categoryCache.computeIfAbsent(entry.id(), k -> FeatureCategory.classify(entry))
                : FeatureCategory.classify(entry);
            for (String ft : rule.featureTypes) {
                if (ft != null && (ft.equalsIgnoreCase(cat.name()) || ft.equalsIgnoreCase(cat.displayName()))) {
                    return true;
                }
            }
        }

        // Mod ID match
        if (rule.mods != null && !rule.mods.isEmpty()) {
            for (String mod : rule.mods) {
                if (mod != null && (mod.equalsIgnoreCase(entry.modId()) || mod.equalsIgnoreCase(entry.modName()))) {
                    return true;
                }
            }
        }

        // Category / Subcategory word-boundary match
        if (rule.categories != null && !rule.categories.isEmpty()) {
            String catNorm = FeatureCategory.normalizeForMatch(entry.category() + " " + entry.subcategory());
            for (String c : rule.categories) {
                if (FeatureCategory.containsKeyword(catNorm, c)) {
                    return true;
                }
            }
        }

        // Keyword word-boundary match against category + subcategory + name
        // (intentionally excludes description and modName to prevent false floods like "Skyblocker" -> "lock"/"block")
        if (rule.keywords != null && !rule.keywords.isEmpty()) {
            String textNorm = FeatureCategory.normalizeForMatch(
                entry.category() + " " + entry.subcategory() + " " + entry.name()
            );
            for (String kw : rule.keywords) {
                if (FeatureCategory.containsKeyword(textNorm, kw)) {
                    return true;
                }
            }
        }

        return false;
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
