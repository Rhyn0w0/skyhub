package dev.skyhub.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import dev.skyhub.SkyHubClient;
import dev.skyhub.model.FeatureCategory;
import dev.skyhub.model.ModCatalog;
import dev.skyhub.model.ModuleLinker;
import dev.skyhub.ui.SettingTreeBuilder;
import dev.skyhub.ui.SkyHubTheme;
import dev.uniconfig.api.AdapterHealth;
import dev.uniconfig.api.ConfigModule;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.runtime.ModEntry;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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

    private static final CustomMenuManager INSTANCE = new CustomMenuManager();
    private static final boolean DEBUG_LAUNCH = detectDebugLaunch();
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
        int adapterIssueCount,
        List<ConfigModule> modules,
        Map<String, ConfigModule> modulesByHudId
    ) {
        public EvaluationResult(
            List<EvaluatedSection> sections,
            Set<String> hiddenSettingIds,
            List<String> unplacedModulePaths,
            List<String> stalePaths,
            int adapterIssueCount
        ) {
            this(sections, hiddenSettingIds, unplacedModulePaths, stalePaths, adapterIssueCount, List.of(), Map.of());
        }

        public static final EvaluationResult EMPTY =
            new EvaluationResult(List.of(), Set.of(), List.of(), List.of(), 0, List.of(), Map.of());

        public boolean hasWarnings() {
            return sections.stream().anyMatch(EvaluatedSection::isWarnings);
        }

        public ConfigModule moduleForHud(HudWidget widget) {
            return widget == null ? null : modulesByHudId.get(widget.id());
        }
    }

    private List<LoadedMenu> loadedMenus = List.of();
    private boolean initialized = false;
    private int generation = 0;

    private CustomMenuManager() {}

    public static CustomMenuManager getInstance() {
        return INSTANCE;
    }

    public int generation() {
        return generation;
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
        if (isDebugLaunch()) {
            cachedDefaultLayout = null;
        }
        reloadFrom(menusDir());
    }

    /**
     * Returns true when running in a Fabric development environment or with a JDWP debugger attached.
     */
    public static boolean isDebugLaunch() {
        return DEBUG_LAUNCH;
    }

    private static boolean detectDebugLaunch() {
        try {
            if (FabricLoader.getInstance().isDevelopmentEnvironment()) {
                return true;
            }
        } catch (Throwable ignored) {
            // Unit tests without FabricLoader initialized
        }
        try {
            for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
                if (arg.startsWith("-agentlib:jdwp") || arg.startsWith("-Xrunjdwp")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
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
        this.generation++;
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
        return parseExplicitLayout(root);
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
                if (key.equalsIgnoreCase("_devOnly") || key.equalsIgnoreCase("_debugOnly")) {
                    try {
                        target.devOnly = val.getAsBoolean();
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
            } else if (val.isJsonObject() && isModuleDefObject(val.getAsJsonObject())) {
                target.items.add(parseModuleDef(key, val.getAsJsonObject()));
            } else if (val.isJsonArray() || val.isJsonObject()) {
                List<String> subSegments = splitSectionKey(key);
                if (!subSegments.isEmpty()) {
                    CustomMenuLayout.ExplicitSection child = resolveSubsectionChain(target, subSegments);
                    parseSectionBody(child, val);
                }
            }
        }
    }

    private static boolean isModuleDefObject(JsonObject obj) {
        if (obj.has("_module") && obj.get("_module").isJsonPrimitive()) {
            try {
                if (obj.get("_module").getAsBoolean()) return true;
            } catch (Exception ignored) {
            }
        }
        return obj.has("_settings") || obj.has("_hud") || obj.has("_huds")
            || obj.has("_toggle") || obj.has("_description");
    }

    private static CustomMenuLayout.ModuleDef parseModuleDef(String title, JsonObject obj) {
        String id = SettingEntry.slugifySegment(title);
        if (obj.has("_id") && obj.get("_id").isJsonPrimitive()) {
            String customId = obj.get("_id").getAsString().trim();
            if (!customId.isEmpty()) id = customId;
        }
        if (id.isEmpty()) {
            id = "module_" + Integer.toHexString(title.hashCode());
        }
        String description = (obj.has("_description") && obj.get("_description").isJsonPrimitive())
            ? obj.get("_description").getAsString().trim()
            : "";
        String color = (obj.has("_color") && obj.get("_color").isJsonPrimitive())
            ? obj.get("_color").getAsString().trim()
            : "";
        String togglePath = (obj.has("_toggle") && obj.get("_toggle").isJsonPrimitive())
            ? obj.get("_toggle").getAsString().trim()
            : "";

        List<String> settings = new ArrayList<>();
        if (obj.has("_settings")) {
            collectStringList(obj.get("_settings"), settings);
        }
        if (obj.has("_items")) {
            collectStringList(obj.get("_items"), settings);
        }

        List<String> huds = new ArrayList<>();
        if (obj.has("_hud")) {
            collectStringList(obj.get("_hud"), huds);
        }
        if (obj.has("_huds")) {
            collectStringList(obj.get("_huds"), huds);
        }

        return new CustomMenuLayout.ModuleDef(
            id, title, description, color,
            List.copyOf(settings), List.copyOf(huds), togglePath
        );
    }

    private static void collectStringList(JsonElement val, List<String> out) {
        if (val == null || val.isJsonNull()) return;
        if (val.isJsonPrimitive()) {
            String s = val.getAsString().trim();
            if (!s.isEmpty()) out.add(s);
        } else if (val.isJsonArray()) {
            for (JsonElement el : val.getAsJsonArray()) {
                collectStringList(el, out);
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
     * Returns a copy of {@code base} with user {@code /skyhub module} overrides applied on top.
     * Existing refs covered by an override path are moved to the new location (or hidden),
     * matching existing sections/subsections case-insensitively or creating new ones on demand.
     */
    public static CustomMenuLayout applyOverrides(
        CustomMenuLayout base,
        List<SkyHubConfig.ModuleOverride> overrides
    ) {
        if (base == null || overrides == null || overrides.isEmpty()) {
            return base;
        }
        CustomMenuLayout copy = copyLayout(base);
        for (SkyHubConfig.ModuleOverride ov : overrides) {
            if (ov == null || ov.path().isBlank()) continue;
            String path = ov.path().trim();

            // 1. Remove any existing refs/hidden entries covered by this override so moves don't duplicate
            for (CustomMenuLayout.ExplicitSection sec : copy.explicitSections) {
                removeCoveredRefs(sec, path);
            }
            copy.hidden.removeIf(h -> refCoveredByOverride(h, path));

            if (ov.hidden()) {
                copy.hidden.add(path);
                continue;
            }
            if (ov.section().isBlank()) continue;

            // 2. Find or create target top-level section (inserted before Mod Settings / Dev)
            CustomMenuLayout.ExplicitSection targetSec = findTopSection(copy.explicitSections, ov.section());
            if (targetSec == null) {
                targetSec = new CustomMenuLayout.ExplicitSection();
                targetSec.title = ov.section().trim();
                targetSec.id = toSectionId(targetSec.title);
                int insertAt = copy.explicitSections.size();
                for (int i = 0; i < copy.explicitSections.size(); i++) {
                    CustomMenuLayout.ExplicitSection s = copy.explicitSections.get(i);
                    if (s.devOnly || "mod_settings".equalsIgnoreCase(s.id)) {
                        insertAt = i;
                        break;
                    }
                }
                copy.explicitSections.add(insertAt, targetSec);
            }

            // 3. Walk or create nested subsections
            CustomMenuLayout.ExplicitSection cursor = targetSec;
            for (String subTitle : ov.subsections()) {
                if (subTitle == null || subTitle.isBlank()) continue;
                String cleanSub = subTitle.trim();
                CustomMenuLayout.ExplicitSection foundSub = findSubsection(cursor, cleanSub);
                if (foundSub == null) {
                    foundSub = new CustomMenuLayout.ExplicitSection();
                    foundSub.title = cleanSub;
                    foundSub.id = toSectionId(cleanSub);
                    cursor.items.add(new CustomMenuLayout.SubsectionRef(foundSub));
                }
                cursor = foundSub;
            }

            cursor.items.add(new CustomMenuLayout.ModuleRef(path, ""));
        }
        return copy;
    }

    public static CustomMenuLayout.ExplicitSection findTopSection(
        List<CustomMenuLayout.ExplicitSection> sections,
        String query
    ) {
        if (sections == null || query == null || query.isBlank()) return null;
        String normQuery = normalizeSegment(query);
        if (normQuery.isEmpty()) return null;
        for (CustomMenuLayout.ExplicitSection sec : sections) {
            if (normalizeSegment(sec.title).equals(normQuery)
                || normalizeSegment(sec.id).equals(normQuery)) {
                return sec;
            }
        }
        return null;
    }

    private static CustomMenuLayout.ExplicitSection findSubsection(
        CustomMenuLayout.ExplicitSection parent,
        String subTitle
    ) {
        String normSub = normalizeSegment(subTitle);
        if (normSub.isEmpty() || parent == null || parent.items == null) return null;
        for (CustomMenuLayout.ExplicitItem item : parent.items) {
            if (item instanceof CustomMenuLayout.SubsectionRef sub) {
                if (normalizeSegment(sub.section().title).equals(normSub)
                    || normalizeSegment(sub.section().id).equals(normSub)) {
                    return sub.section();
                }
            }
        }
        return null;
    }

    private static void removeCoveredRefs(CustomMenuLayout.ExplicitSection sec, String overridePath) {
        if (sec == null || sec.items == null) return;
        sec.items.removeIf(item ->
            item instanceof CustomMenuLayout.ModuleRef ref && refCoveredByOverride(ref.path(), overridePath)
        );
        for (int i = 0; i < sec.items.size(); i++) {
            CustomMenuLayout.ExplicitItem item = sec.items.get(i);
            if (item instanceof CustomMenuLayout.SubsectionRef sub) {
                removeCoveredRefs(sub.section(), overridePath);
            } else if (item instanceof CustomMenuLayout.ModuleDef def && !def.settings().isEmpty()) {
                List<String> remaining = new ArrayList<>();
                boolean changed = false;
                for (String p : def.settings()) {
                    if (refCoveredByOverride(p, overridePath)) {
                        changed = true;
                    } else {
                        remaining.add(p);
                    }
                }
                if (changed) {
                    if (remaining.isEmpty() && def.huds().isEmpty()) {
                        sec.items.remove(i--);
                    } else {
                        sec.items.set(i, new CustomMenuLayout.ModuleDef(
                            def.id(), def.title(), def.description(), def.color(),
                            List.copyOf(remaining), def.huds(), def.togglePath()
                        ));
                    }
                }
            }
        }
    }

    private static boolean refCoveredByOverride(String refPath, String overridePath) {
        if (refPath == null || overridePath == null) return false;
        String cleanRef = refPath.trim();
        String cleanOv = overridePath.trim();
        if (cleanRef.isEmpty() || cleanOv.isEmpty()) return false;
        if (cleanRef.equalsIgnoreCase(cleanOv)) return true;

        String refBase = isUnwrapWildcard(cleanRef) ? stripTrailingDotStar(cleanRef) : cleanRef;
        String ovBase = isUnwrapWildcard(cleanOv) ? stripTrailingDotStar(cleanOv) : cleanOv;

        if (ovBase.contains("*")) {
            return globMatch(cleanOv, cleanRef) || globMatch(ovBase, refBase);
        }
        String[] ovSegs = normalizePathSegments(ovBase);
        String[] refSegs = normalizePathSegments(refBase);
        return ovSegs.length > 0 && segmentsPrefixMatch(ovSegs, refSegs);
    }

    private static CustomMenuLayout copyLayout(CustomMenuLayout src) {
        CustomMenuLayout copy = new CustomMenuLayout();
        copy.name = src.name;
        copy.description = src.description;
        copy.hidden = src.hidden != null ? new ArrayList<>(src.hidden) : new ArrayList<>();
        copy.explicitSections = new ArrayList<>();
        if (src.explicitSections != null) {
            for (CustomMenuLayout.ExplicitSection sec : src.explicitSections) {
                copy.explicitSections.add(copySection(sec));
            }
        }
        return copy;
    }

    private static CustomMenuLayout.ExplicitSection copySection(CustomMenuLayout.ExplicitSection src) {
        CustomMenuLayout.ExplicitSection copy = new CustomMenuLayout.ExplicitSection();
        copy.id = src.id;
        copy.title = src.title;
        copy.subtitle = src.subtitle;
        copy.color = src.color;
        copy.dividerAfter = src.dividerAfter;
        copy.devOnly = src.devOnly;
        copy.items = new ArrayList<>();
        if (src.items != null) {
            for (CustomMenuLayout.ExplicitItem item : src.items) {
                if (item instanceof CustomMenuLayout.ModuleRef ref) {
                    copy.items.add(new CustomMenuLayout.ModuleRef(ref.path(), ref.customLabel()));
                } else if (item instanceof CustomMenuLayout.SubsectionRef sub) {
                    copy.items.add(new CustomMenuLayout.SubsectionRef(copySection(sub.section())));
                } else if (item instanceof CustomMenuLayout.ModuleDef def) {
                    copy.items.add(new CustomMenuLayout.ModuleDef(
                        def.id(), def.title(), def.description(), def.color(),
                        List.copyOf(def.settings()), List.copyOf(def.huds()), def.togglePath()
                    ));
                }
            }
        }
        return copy;
    }

    private static String toSectionId(String title) {
        StringBuilder sb = new StringBuilder();
        boolean prevUnderscore = false;
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
                prevUnderscore = false;
            } else if (!prevUnderscore && !sb.isEmpty()) {
                sb.append('_');
                prevUnderscore = true;
            }
        }
        String res = sb.toString();
        while (res.endsWith("_")) res = res.substring(0, res.length() - 1);
        return res.isEmpty() ? "custom" : res;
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
        return evaluateFull(layout, scopedSettings, scopedMods, true);
    }

    public static EvaluationResult evaluateFull(
        CustomMenuLayout layout,
        List<SettingEntry> scopedSettings,
        List<ModEntry> scopedMods,
        boolean includeDev
    ) {
        return evaluateFull(layout, scopedSettings, scopedMods, List.of(), includeDev);
    }

    public static EvaluationResult evaluateFull(
        CustomMenuLayout layout,
        List<SettingEntry> scopedSettings,
        List<ModEntry> scopedMods,
        List<HudWidget> scopedHuds,
        boolean includeDev
    ) {
        if (layout == null || !layout.hasContent()) {
            return EvaluationResult.EMPTY;
        }
        List<SettingEntry> safeSettings = scopedSettings != null ? scopedSettings : List.of();
        List<ModEntry> safeMods = scopedMods != null ? scopedMods : List.of();
        List<HudWidget> safeHuds = scopedHuds != null ? scopedHuds : List.of();

        List<CompiledModuleRule> moduleRules = new ArrayList<>();
        Map<CustomMenuLayout.ModuleRef, CompiledModuleRule> ruleByRef = new IdentityHashMap<>();
        Map<CustomMenuLayout.ModuleDef, List<CompiledModuleRule>> rulesByDef = new IdentityHashMap<>();
        for (CustomMenuLayout.ExplicitSection sec : layout.explicitSections) {
            collectModuleRules(sec, sec.title, moduleRules, ruleByRef, rulesByDef);
        }

        List<CompiledHiddenRule> hiddenRules = new ArrayList<>();
        if (layout.hidden != null) {
            for (String h : layout.hidden) {
                if (h != null && !h.isBlank()) {
                    hiddenRules.add(new CompiledHiddenRule(h, hiddenRules.size()));
                }
            }
        }

        RuleIndex<CompiledModuleRule> moduleIndex = buildRuleIndex(moduleRules);
        RuleIndex<CompiledHiddenRule> hiddenIndex = buildRuleIndex(hiddenRules);
        boolean anyWildcardRules = moduleIndex.hasWildcards() || hiddenIndex.hasWildcards();

        Set<String> hiddenSettingIds = new LinkedHashSet<>();
        List<SettingEntry> unplacedSettings = new ArrayList<>();

        for (SettingEntry entry : safeSettings) {
            String[] setSegs = normalizePathSegments(entry.settingPath());
            String[] modSegs = normalizePathSegments(entry.modulePath());
            String strippedSetting = anyWildcardRules ? stripSeparatorsPreserveDotsAndStars(entry.settingPath()) : null;
            String strippedModule = anyWildcardRules ? stripSeparatorsPreserveDotsAndStars(entry.modulePath()) : null;

            MatchOutcome<CompiledModuleRule> bestRuleMatch = moduleIndex.findBest(entry, setSegs, modSegs, strippedSetting, strippedModule);
            MatchOutcome<CompiledHiddenRule> bestHiddenMatch = hiddenIndex.findBest(entry, setSegs, modSegs, strippedSetting, strippedModule);

            if (bestHiddenMatch != null && bestHiddenMatch.score() >= (bestRuleMatch != null ? bestRuleMatch.score() : -1)) {
                hiddenSettingIds.add(entry.id());
            } else if (bestRuleMatch != null) {
                bestRuleMatch.rule().matchedEntries.add(entry);
            } else {
                unplacedSettings.add(entry);
            }
        }

        ModuleLinker.HudIndex hudIndex = ModuleLinker.HudIndex.of(safeHuds);

        // Build evaluated sidebar sections in declared order
        List<EvaluatedSection> sections = new ArrayList<>(layout.explicitSections.size() + 1);
        List<ConfigModule> evaluatedModules = new ArrayList<>();
        int devSectionIdx = -1;
        for (int i = 0; i < layout.explicitSections.size(); i++) {
            CustomMenuLayout.ExplicitSection sec = layout.explicitSections.get(i);
            if (sec.devOnly && !includeDev) {
                continue;
            }
            String id = (sec.id != null && !sec.id.isBlank()) ? sec.id : ("section_" + i);
            String title = (sec.title != null && !sec.title.isBlank()) ? sec.title : id;
            String subtitle = sec.subtitle != null ? sec.subtitle : "";
            int accent = resolveExplicitSectionColor(sec, i);

            List<SettingEntry> sectionEntries = new ArrayList<>();
            List<SettingTreeBuilder.SectionNode> roots = buildExplicitRootNodes(
                sec, ruleByRef, rulesByDef, hudIndex, accent, sectionEntries, evaluatedModules
            );
            for (SettingTreeBuilder.SectionNode root : roots) {
                recomputeTotal(root);
            }

            if (sec.devOnly && devSectionIdx < 0) {
                devSectionIdx = sections.size();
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

        if (includeDev && (!adapterNotices.isEmpty() || !staleNotices.isEmpty() || !unplacedSettings.isEmpty())) {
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
                        ModCatalog.accentColor(first.modId()),
                        badge
                    );
                    modNode.setModulePath(me.getKey());
                    modNode.entries().addAll(entries);
                    ConfigModule unplacedMod = ModuleLinker.buildModule(
                        me.getKey(), modNode.title(), "", me.getKey(), entries, hudIndex, List.of(), null
                    );
                    modNode.setModule(unplacedMod);
                    evaluatedModules.add(unplacedMod);
                    recomputeTotal(modNode);
                    unplacedRoot.children().put(modNode.key(), modNode);
                }
                recomputeTotal(unplacedRoot);
                warnRoots.add(unplacedRoot);
            }

            int warningCount = adapterNotices.size() + staleNotices.size() + unplacedModulePaths.size();
            String warnSubtitle = buildWarningsSubtitle(adapterNotices.size(), staleNotices.size(), unplacedModulePaths.size());
            int warnAccent = hasHardAdapterFailure ? SkyHubTheme.ACCENT_RED : SkyHubTheme.ACCENT_AMBER;

            if (devSectionIdx >= 0) {
                EvaluatedSection dev = sections.get(devSectionIdx);
                List<SettingEntry> mergedEntries = new ArrayList<>(dev.entries().size() + unplacedSettings.size());
                mergedEntries.addAll(unplacedSettings);
                mergedEntries.addAll(dev.entries());

                List<SettingTreeBuilder.SectionNode> mergedRoots = new ArrayList<>(warnRoots.size() + dev.roots().size());
                mergedRoots.addAll(warnRoots);
                mergedRoots.addAll(dev.roots());

                String mergedSubtitle = dev.subtitle().isEmpty()
                    ? warnSubtitle
                    : (dev.subtitle() + " \u2022 " + warnSubtitle);

                sections.set(devSectionIdx, new EvaluatedSection(
                    dev.id(),
                    dev.title(),
                    mergedSubtitle,
                    hasHardAdapterFailure ? SkyHubTheme.ACCENT_RED : dev.accentColor(),
                    dev.dividerAfter(),
                    List.copyOf(mergedEntries),
                    List.copyOf(mergedRoots),
                    mergedEntries.size(),
                    true
                ));
            } else {
                if (!sections.isEmpty()) {
                    int lastIdx = sections.size() - 1;
                    sections.set(lastIdx, sections.get(lastIdx).withDividerAfter(true));
                }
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
        }

        return new EvaluationResult(
            List.copyOf(sections),
            Set.copyOf(hiddenSettingIds),
            unplacedModulePaths,
            List.copyOf(stalePaths),
            adapterNotices.size(),
            List.copyOf(evaluatedModules),
            ModuleLinker.indexByHudId(evaluatedModules)
        );
    }

    private sealed abstract static class CompiledRuleBase permits CompiledModuleRule, CompiledHiddenRule {
        final int order;
        final String rawPattern;
        final String[] normalizedSegments;
        final boolean hasWildcard;
        final boolean unwrapInline;
        final boolean simplePrefixUnwrap;
        final Pattern rawGlob;
        final Pattern strippedGlob;
        final int wildcardSpecificity;
        boolean anyMatch = false;

        CompiledRuleBase(String rawPattern, int order) {
            this.order = order;
            this.rawPattern = rawPattern.trim();
            this.hasWildcard = this.rawPattern.contains("*");
            this.unwrapInline = isUnwrapWildcard(this.rawPattern);
            String basePattern = this.unwrapInline ? stripTrailingDotStar(this.rawPattern) : this.rawPattern;
            this.simplePrefixUnwrap = this.unwrapInline && !basePattern.contains("*");
            this.normalizedSegments = normalizePathSegments(basePattern);
            if (this.hasWildcard && !this.simplePrefixUnwrap) {
                this.rawGlob = compileGlob(this.rawPattern);
                this.strippedGlob = compileGlob(stripSeparatorsPreserveDotsAndStars(this.rawPattern));
                this.wildcardSpecificity = computeWildcardSpecificity(this.rawPattern);
            } else {
                this.rawGlob = null;
                this.strippedGlob = null;
                this.wildcardSpecificity = -1;
            }
        }
    }

    private static final class CompiledModuleRule extends CompiledRuleBase {
        final CustomMenuLayout.ModuleRef ref;
        final String location;
        final String normalizedPattern;
        final List<SettingEntry> matchedEntries = new ArrayList<>();

        CompiledModuleRule(CustomMenuLayout.ModuleRef ref, String location, int order) {
            this(ref, ref.path(), location, order);
        }

        CompiledModuleRule(CustomMenuLayout.ModuleRef ref, String rawPattern, String location, int order) {
            super(rawPattern, order);
            this.ref = ref;
            this.location = location;
            this.normalizedPattern = this.rawPattern;
        }
    }

    private static final class CompiledHiddenRule extends CompiledRuleBase {
        final String rawPath;

        CompiledHiddenRule(String rawPath, int order) {
            super(rawPath, order);
            this.rawPath = this.rawPattern;
        }
    }

    private record MatchOutcome<T extends CompiledRuleBase>(T rule, int score) {}

    private static final class RuleTrieNode<T extends CompiledRuleBase> {
        Map<String, RuleTrieNode<T>> children;
        List<T> rules;
    }

    private static final class RuleIndex<T extends CompiledRuleBase> {
        private final RuleTrieNode<T> root = new RuleTrieNode<>();
        private final Map<String, List<T>> wildcardByFirstSeg = new HashMap<>();
        private final List<T> globalWildcards = new ArrayList<>();
        private final boolean empty;
        private final boolean hasWildcards;

        RuleIndex(List<T> allRules) {
            this.empty = allRules.isEmpty();
            boolean wild = false;
            for (T rule : allRules) {
                if (rule.hasWildcard && !rule.simplePrefixUnwrap) {
                    wild = true;
                    if (rule.normalizedSegments.length > 0 && !firstRawSegmentContainsWildcard(rule.rawPattern)) {
                        wildcardByFirstSeg.computeIfAbsent(rule.normalizedSegments[0], k -> new ArrayList<>(2)).add(rule);
                    } else {
                        globalWildcards.add(rule);
                    }
                } else if (rule.normalizedSegments.length > 0) {
                    RuleTrieNode<T> cur = root;
                    for (String seg : rule.normalizedSegments) {
                        if (cur.children == null) cur.children = new HashMap<>(4);
                        cur = cur.children.computeIfAbsent(seg, k -> new RuleTrieNode<>());
                    }
                    if (cur.rules == null) cur.rules = new ArrayList<>(1);
                    cur.rules.add(rule);
                }
            }
            this.hasWildcards = wild;
        }

        boolean hasWildcards() {
            return hasWildcards;
        }

        MatchOutcome<T> findBest(
            SettingEntry entry,
            String[] setSegs,
            String[] modSegs,
            String strippedSetting,
            String strippedModule
        ) {
            if (empty) return null;
            T best = null;
            int bestScore = -1;

            // 1. O(depth) segment trie lookup for exact/prefix and simple prefix.* unwrap rules
            if (setSegs.length > 0 && root.children != null) {
                RuleTrieNode<T> cur = root;
                for (int i = 0; i < setSegs.length; i++) {
                    if (cur.children == null) break;
                    cur = cur.children.get(setSegs[i]);
                    if (cur == null) break;
                    if (cur.rules != null) {
                        int depth = i + 1;
                        for (T rule : cur.rules) {
                            int score;
                            if (rule.simplePrefixUnwrap) {
                                score = depth * 100 + 20;
                            } else if (depth == setSegs.length) {
                                score = depth * 100 + 50;
                            } else if (depth == modSegs.length) {
                                score = depth * 100 + 25;
                            } else {
                                score = depth * 100;
                            }
                            rule.anyMatch = true;
                            if (score > bestScore || (score == bestScore && best != null && rule.order < best.order)) {
                                bestScore = score;
                                best = rule;
                            }
                        }
                    }
                }
            }

            // 2. General wildcard rules (bucketed by first segment + global)
            if (hasWildcards) {
                if (setSegs.length > 0) {
                    List<T> bucket = wildcardByFirstSeg.get(setSegs[0]);
                    if (bucket != null) {
                        for (T rule : bucket) {
                            int score = matchCompiledWildcard(rule, entry, strippedSetting, strippedModule);
                            if (score > 0) {
                                rule.anyMatch = true;
                                if (score > bestScore || (score == bestScore && best != null && rule.order < best.order)) {
                                    bestScore = score;
                                    best = rule;
                                }
                            }
                        }
                    }
                }
                for (T rule : globalWildcards) {
                    int score = matchCompiledWildcard(rule, entry, strippedSetting, strippedModule);
                    if (score > 0) {
                        rule.anyMatch = true;
                        if (score > bestScore || (score == bestScore && best != null && rule.order < best.order)) {
                            bestScore = score;
                            best = rule;
                        }
                    }
                }
            }

            return best != null ? new MatchOutcome<>(best, bestScore) : null;
        }
    }

    private static <T extends CompiledRuleBase> RuleIndex<T> buildRuleIndex(List<T> rules) {
        return new RuleIndex<>(rules);
    }

    private static int matchCompiledWildcard(
        CompiledRuleBase rule,
        SettingEntry entry,
        String strippedSetting,
        String strippedModule
    ) {
        if (rule.rawGlob == null) return -1;
        if (rule.rawGlob.matcher(entry.settingPath()).matches()
            || rule.rawGlob.matcher(entry.modulePath()).matches()
            || (rule.strippedGlob != null && (
                rule.strippedGlob.matcher(strippedSetting).matches()
                || rule.strippedGlob.matcher(strippedModule).matches()
            ))) {
            return rule.wildcardSpecificity;
        }
        return -1;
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
        Map<CustomMenuLayout.ModuleRef, CompiledModuleRule> byRef,
        Map<CustomMenuLayout.ModuleDef, List<CompiledModuleRule>> byDef
    ) {
        if (sec == null || sec.items == null) return;
        for (CustomMenuLayout.ExplicitItem item : sec.items) {
            if (item instanceof CustomMenuLayout.ModuleRef ref) {
                CompiledModuleRule compiled = new CompiledModuleRule(ref, location, out.size());
                out.add(compiled);
                byRef.put(ref, compiled);
            } else if (item instanceof CustomMenuLayout.ModuleDef def) {
                List<CompiledModuleRule> defRules = new ArrayList<>(def.settings().size());
                String defLocation = location + " \u203A " + def.title();
                for (String path : def.settings()) {
                    if (path == null || path.isBlank()) continue;
                    CompiledModuleRule compiled = new CompiledModuleRule(null, path, defLocation, out.size());
                    out.add(compiled);
                    defRules.add(compiled);
                }
                byDef.put(def, defRules);
            } else if (item instanceof CustomMenuLayout.SubsectionRef sub) {
                collectModuleRules(sub.section(), location + " \u203A " + sub.section().title, out, byRef, byDef);
            }
        }
    }

    private static List<SettingTreeBuilder.SectionNode> buildExplicitRootNodes(
        CustomMenuLayout.ExplicitSection topSec,
        Map<CustomMenuLayout.ModuleRef, CompiledModuleRule> ruleByRef,
        Map<CustomMenuLayout.ModuleDef, List<CompiledModuleRule>> rulesByDef,
        ModuleLinker.HudIndex hudIndex,
        int fallbackAccent,
        List<SettingEntry> sectionEntriesOut,
        List<ConfigModule> modulesOut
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
                    sub.section(), ruleByRef, rulesByDef, hudIndex, keyBase, 0, fallbackAccent, sectionEntriesOut, modulesOut
                );
                if (subNode != null && hasVisibleContent(subNode)) {
                    roots.add(subNode);
                }
            } else if (item instanceof CustomMenuLayout.ModuleDef def) {
                if (pendingInline != null && !pendingInline.entries().isEmpty()) {
                    recomputeTotal(pendingInline);
                    roots.add(pendingInline);
                    pendingInline = null;
                }
                SettingTreeBuilder.SectionNode modNode = buildModuleDefNode(
                    def, rulesByDef.get(def), hudIndex, keyBase, 0, fallbackAccent, sectionEntriesOut, modulesOut
                );
                if (modNode != null) {
                    roots.add(modNode);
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
                    roots.addAll(buildModuleRefNodes(rule, keyBase, 0, hudIndex, modulesOut));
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
        Map<CustomMenuLayout.ModuleDef, List<CompiledModuleRule>> rulesByDef,
        ModuleLinker.HudIndex hudIndex,
        String keyPath,
        int depth,
        int parentAccent,
        List<SettingEntry> sectionEntriesOut,
        List<ConfigModule> modulesOut
    ) {
        int accent = CustomMenuLayout.parseColor(sec.color, parentAccent);
        SettingTreeBuilder.SectionNode node = new SettingTreeBuilder.SectionNode(keyPath, sec.title, depth, accent, null);

        int idx = 0;
        for (CustomMenuLayout.ExplicitItem item : sec.items) {
            String childKey = keyPath + "\u001F" + (idx++);
            if (item instanceof CustomMenuLayout.SubsectionRef sub) {
                SettingTreeBuilder.SectionNode childNode = buildExplicitSubNode(
                    sub.section(), ruleByRef, rulesByDef, hudIndex, childKey, depth + 1, accent, sectionEntriesOut, modulesOut
                );
                if (childNode != null && hasVisibleContent(childNode)) {
                    node.addOrderedChild(childNode);
                }
            } else if (item instanceof CustomMenuLayout.ModuleDef def) {
                SettingTreeBuilder.SectionNode modNode = buildModuleDefNode(
                    def, rulesByDef.get(def), hudIndex, childKey, depth + 1, accent, sectionEntriesOut, modulesOut
                );
                if (modNode != null) {
                    node.addOrderedChild(modNode);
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
                    for (SettingTreeBuilder.SectionNode mNode : buildModuleRefNodes(rule, childKey, depth + 1, hudIndex, modulesOut)) {
                        node.addOrderedChild(mNode);
                    }
                }
            }
        }

        recomputeTotal(node);
        return node;
    }

    private static boolean hasVisibleContent(SettingTreeBuilder.SectionNode node) {
        if (node.totalSettings() > 0) return true;
        if (node.isModule() && node.module().hasHud()) return true;
        for (SettingTreeBuilder.SectionNode child : node.children().values()) {
            if (hasVisibleContent(child)) return true;
        }
        return false;
    }

    private static SettingTreeBuilder.SectionNode buildModuleDefNode(
        CustomMenuLayout.ModuleDef def,
        List<CompiledModuleRule> rules,
        ModuleLinker.HudIndex hudIndex,
        String keyPath,
        int depth,
        int fallbackAccent,
        List<SettingEntry> sectionEntriesOut,
        List<ConfigModule> modulesOut
    ) {
        Map<String, SettingEntry> combined = new LinkedHashMap<>();
        if (rules != null) {
            for (CompiledModuleRule r : rules) {
                for (SettingEntry e : r.matchedEntries) {
                    combined.putIfAbsent(e.id(), e);
                }
            }
        }
        List<SettingEntry> entries = List.copyOf(combined.values());
        String primaryPath = !entries.isEmpty()
            ? entries.getFirst().modulePath()
            : (!def.settings().isEmpty() ? def.settings().getFirst() : def.id());

        ConfigModule module = ModuleLinker.buildModule(
            "module:" + def.id(),
            def.title(),
            def.description(),
            primaryPath,
            entries,
            hudIndex,
            def.huds(),
            def.togglePath()
        );

        if (entries.isEmpty() && !module.hasHud()) {
            return null;
        }

        sectionEntriesOut.addAll(entries);
        modulesOut.add(module);

        String badge = !module.modId().isBlank()
            ? ModCatalog.shortLabel(module.modId(), module.modName())
            : null;
        int defaultAccent = !module.modId().isBlank()
            ? ModCatalog.accentColor(module.modId())
            : fallbackAccent;
        int accent = CustomMenuLayout.parseColor(def.color(), defaultAccent);

        SettingTreeBuilder.SectionNode node = new SettingTreeBuilder.SectionNode(
            keyPath, module.title(), depth, accent, badge
        );
        node.setModulePath(module.modulePath());
        node.setModule(module);
        node.entries().addAll(entries);
        recomputeTotal(node);
        return node;
    }

    private static boolean shouldUnwrapInline(CompiledModuleRule rule) {
        if (rule.ref == null) return false;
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
        int depth,
        ModuleLinker.HudIndex hudIndex,
        List<ConfigModule> modulesOut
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
                keyPrefix, title, depth, ModCatalog.accentColor(first.modId()), badge
            );
            node.setModulePath(only.getKey());
            node.entries().addAll(entries);
            ConfigModule module = ModuleLinker.buildModule(
                only.getKey(), title, "", only.getKey(), entries, hudIndex, List.of(), null
            );
            node.setModule(module);
            modulesOut.add(module);
            recomputeTotal(node);
            return List.of(node);
        }

        if (customLabel != null && !customLabel.isBlank()) {
            SettingEntry first = rule.matchedEntries.getFirst();
            boolean singleMod = rule.matchedEntries.stream().allMatch(e -> e.modId().equals(first.modId()));
            String badge = singleMod ? ModCatalog.shortLabel(first.modId(), first.modName()) : null;
            int accent = singleMod ? ModCatalog.accentColor(first.modId()) : SkyHubTheme.ACCENT_CYAN;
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
                    ModCatalog.accentColor(f.modId()),
                    childBadge
                );
                child.setModulePath(me.getKey());
                child.entries().addAll(entries);
                ConfigModule childMod = ModuleLinker.buildModule(
                    me.getKey(), child.title(), "", me.getKey(), entries, hudIndex, List.of(), null
                );
                child.setModule(childMod);
                modulesOut.add(childMod);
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
                ModCatalog.accentColor(f.modId()),
                badge
            );
            node.setModulePath(me.getKey());
            node.entries().addAll(entries);
            ConfigModule module = ModuleLinker.buildModule(
                me.getKey(), node.title(), "", me.getKey(), entries, hudIndex, List.of(), null
            );
            node.setModule(module);
            modulesOut.add(module);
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
                    ModCatalog.shortLabel(mod.modId(), mod.displayName()),
                    degraded ? SkyHubTheme.ACCENT_AMBER : SkyHubTheme.ACCENT_RED,
                    mod.hasNativeMenu() ? "Native Menu \u2197" : null,
                    null,
                    mod.hasNativeMenu() ? mod.modId() : null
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
                || globMatch(stripSeparatorsPreserveDotsAndStars(rawPattern), stripSeparatorsPreserveDotsAndStars(entry.modulePath()))) {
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
        int len = path.length();
        List<String> out = new ArrayList<>(5);
        StringBuilder sb = new StringBuilder(24);
        for (int i = 0; i < len; i++) {
            char c = path.charAt(i);
            if (c == '.') {
                if (!sb.isEmpty()) {
                    out.add(sb.toString());
                    sb.setLength(0);
                }
            } else if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        if (!sb.isEmpty()) {
            out.add(sb.toString());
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

    public static Pattern compileGlob(String pattern) {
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
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE);
    }

    public static boolean globMatch(String pattern, String value) {
        if (pattern == null || value == null || pattern.isBlank()) return false;
        if (!pattern.contains("*")) {
            return pattern.equalsIgnoreCase(value);
        }
        return compileGlob(pattern).matcher(value).matches();
    }
}
