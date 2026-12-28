package dev.skyhub.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import dev.skyhub.SkyHubClient;
import net.fabricmc.loader.api.FabricLoader;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Lightweight persisted preferences for SkyHub itself (stored in config/skyhub.json).
 * Never duplicates other mods' settings — only stores SkyHub's own UI preferences.
 * Default-enabled mods are loaded from {@code /assets/skyhub/mods/default.jsonc};
 * user toggles are persisted as compact {@code enabledMods}/{@code disabledMods} overrides.
 */
public final class SkyHubConfig {
    private static final String BUNDLED_DEFAULT_MODS_RESOURCE = "/assets/skyhub/mods/default.jsonc";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Set<String> DEFAULT_ENABLED_MODS = loadDefaultEnabledMods();
    private static SkyHubConfig instance = new SkyHubConfig();
    private static long stateVersion = 0L;

    public static long stateVersion() {
        return stateVersion;
    }

    private static void bumpStateVersion() {
        stateVersion++;
    }

    public record ModuleOverride(
        String path,
        String section,
        List<String> subsections,
        boolean hidden
    ) {
        public ModuleOverride {
            path = path == null ? "" : path.trim();
            section = section == null ? "" : section.trim();
            subsections = subsections == null ? List.of() : List.copyOf(subsections);
        }

        public String targetDisplay() {
            if (hidden) return "Hidden";
            if (subsections.isEmpty()) return section;
            return section + " / " + String.join(" / ", subsections);
        }
    }

    /** Mod IDs not in mods/default.jsonc that the user explicitly toggled ON. */
    private Set<String> enabledMods = new LinkedHashSet<>();
    /** Mod IDs in mods/default.jsonc that the user explicitly toggled OFF. */
    private Set<String> disabledMods = new LinkedHashSet<>();
    /** Mod IDs starred as favorites in SkyHub Mods (pinned to the top of mod lists). */
    private Set<String> favoriteMods = new LinkedHashSet<>();
    /** User-defined module placement/hide overrides added via /skyhub module. */
    private List<ModuleOverride> moduleOverrides = new ArrayList<>();
    /** Optional custom menu file name inside config/skyhub/menus/ (blank = bundled Default layout). */
    private String customMenuFile = "";
    private boolean hudSnappingDefault = true;

    private static Set<String> loadDefaultEnabledMods() {
        try (InputStream in = SkyHubConfig.class.getResourceAsStream(BUNDLED_DEFAULT_MODS_RESOURCE)) {
            if (in == null) {
                SkyHubClient.LOGGER.warn("[SkyHub] Bundled default mods resource missing: {}", BUNDLED_DEFAULT_MODS_RESOURCE);
                return Set.of();
            }
            try (JsonReader reader = new JsonReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                reader.setStrictness(Strictness.LENIENT);
                JsonElement root = JsonParser.parseReader(reader);
                JsonArray arr = null;
                if (root != null && root.isJsonArray()) {
                    arr = root.getAsJsonArray();
                } else if (root != null && root.isJsonObject()) {
                    JsonObject obj = root.getAsJsonObject();
                    JsonElement el = obj.get("defaultEnabled");
                    if (el != null && el.isJsonArray()) {
                        arr = el.getAsJsonArray();
                    }
                }
                if (arr == null) return Set.of();
                Set<String> out = new LinkedHashSet<>();
                for (JsonElement item : arr) {
                    if (item != null && item.isJsonPrimitive()) {
                        String id = item.getAsString().trim();
                        if (!id.isEmpty()) {
                            out.add(id);
                        }
                    }
                }
                return Collections.unmodifiableSet(out);
            }
        } catch (Throwable t) {
            SkyHubClient.LOGGER.warn("[SkyHub] Failed to parse {}: {}", BUNDLED_DEFAULT_MODS_RESOURCE, t.toString());
            return Set.of();
        }
    }

    public static Set<String> defaultEnabledMods() {
        return DEFAULT_ENABLED_MODS;
    }

    public static SkyHubConfig get() {
        return instance;
    }

    public static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("skyhub.json");
    }

    public static void load() {
        Path path = configPath();
        if (!Files.exists(path)) {
            instance = new SkyHubConfig();
            bumpStateVersion();
            return;
        }
        try {
            String json = Files.readString(path);
            instance = fromJson(json);
        } catch (Throwable t) {
            SkyHubClient.LOGGER.warn("[SkyHub] Could not read skyhub.json, using defaults: {}", t.toString());
            instance = new SkyHubConfig();
        }
        bumpStateVersion();
    }

    static SkyHubConfig fromJson(String json) {
        SkyHubConfig loaded = GSON.fromJson(json, SkyHubConfig.class);
        if (loaded == null) {
            return new SkyHubConfig();
        }
        loaded.enabledMods = sanitizeIdSet(loaded.enabledMods);
        loaded.disabledMods = sanitizeIdSet(loaded.disabledMods);
        loaded.favoriteMods = sanitizeIdSet(loaded.favoriteMods);
        loaded.moduleOverrides = sanitizeModuleOverrides(loaded.moduleOverrides);
        if (loaded.customMenuFile == null) {
            loaded.customMenuFile = "";
        }
        return loaded;
    }

    private static List<ModuleOverride> sanitizeModuleOverrides(List<ModuleOverride> raw) {
        List<ModuleOverride> out = new ArrayList<>();
        if (raw == null) return out;
        for (ModuleOverride ov : raw) {
            if (ov == null || ov.path() == null || ov.path().isBlank()) continue;
            if (!ov.hidden() && (ov.section() == null || ov.section().isBlank())) continue;
            List<String> cleanSubs = new ArrayList<>();
            if (ov.subsections() != null) {
                for (String s : ov.subsections()) {
                    if (s != null && !s.isBlank()) {
                        cleanSubs.add(s.trim());
                    }
                }
            }
            out.add(new ModuleOverride(ov.path().trim(), ov.hidden() ? "" : ov.section().trim(), cleanSubs, ov.hidden()));
        }
        return out;
    }

    String toJson() {
        return GSON.toJson(this);
    }

    private static Set<String> sanitizeIdSet(Set<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw != null) {
            for (String id : raw) {
                if (id != null && !id.isBlank()) {
                    out.add(id.trim());
                }
            }
        }
        return out;
    }

    public static void save() {
        try {
            Path path = configPath();
            Files.createDirectories(path.getParent());
            Files.writeString(path, instance.toJson());
        } catch (Throwable t) {
            SkyHubClient.LOGGER.warn("[SkyHub] Could not save skyhub.json: {}", t.toString());
        }
    }

    public boolean isModEnabled(String modId) {
        if (modId == null || modId.isBlank()) return true;
        if (enabledMods.contains(modId)) return true;
        if (disabledMods.contains(modId)) return false;
        return DEFAULT_ENABLED_MODS.contains(modId);
    }

    public void setModEnabled(String modId, boolean enabled) {
        if (modId == null || modId.isBlank()) return;
        boolean defaultOn = DEFAULT_ENABLED_MODS.contains(modId);
        if (enabled) {
            disabledMods.remove(modId);
            if (defaultOn) {
                enabledMods.remove(modId);
            } else {
                enabledMods.add(modId);
            }
        } else {
            enabledMods.remove(modId);
            if (defaultOn) {
                disabledMods.add(modId);
            } else {
                disabledMods.remove(modId);
            }
        }
        bumpStateVersion();
    }

    public boolean toggleModEnabled(String modId) {
        boolean next = !isModEnabled(modId);
        setModEnabled(modId, next);
        return next;
    }

    public Set<String> enabledMods() {
        return Collections.unmodifiableSet(enabledMods);
    }

    public Set<String> disabledMods() {
        return Collections.unmodifiableSet(disabledMods);
    }

    public boolean isModFavorite(String modId) {
        if (modId == null || modId.isBlank()) return false;
        return favoriteMods.contains(modId);
    }

    public void setModFavorite(String modId, boolean favorite) {
        if (modId == null || modId.isBlank()) return;
        if (favorite) {
            favoriteMods.add(modId);
        } else {
            favoriteMods.remove(modId);
        }
        bumpStateVersion();
    }

    public boolean toggleModFavorite(String modId) {
        boolean next = !isModFavorite(modId);
        setModFavorite(modId, next);
        return next;
    }

    public Set<String> favoriteMods() {
        return Collections.unmodifiableSet(favoriteMods);
    }

    public List<ModuleOverride> moduleOverrides() {
        return Collections.unmodifiableList(moduleOverrides);
    }

    public void setModuleOverride(String path, String section, List<String> subsections) {
        if (path == null || path.isBlank() || section == null || section.isBlank()) return;
        String cleanPath = path.trim();
        removeModuleOverride(cleanPath);
        List<String> cleanSubs = new ArrayList<>();
        if (subsections != null) {
            for (String s : subsections) {
                if (s != null && !s.isBlank()) {
                    cleanSubs.add(s.trim());
                }
            }
        }
        moduleOverrides.add(new ModuleOverride(cleanPath, section.trim(), cleanSubs, false));
        bumpStateVersion();
    }

    public void hideModuleOverride(String path) {
        if (path == null || path.isBlank()) return;
        String cleanPath = path.trim();
        removeModuleOverride(cleanPath);
        moduleOverrides.add(new ModuleOverride(cleanPath, "", List.of(), true));
        bumpStateVersion();
    }

    public boolean removeModuleOverride(String path) {
        if (path == null || path.isBlank()) return false;
        String target = normalizeOverrideKey(path);
        boolean removed = moduleOverrides.removeIf(ov -> normalizeOverrideKey(ov.path()).equals(target));
        if (removed) bumpStateVersion();
        return removed;
    }

    public int clearModuleOverrides() {
        int count = moduleOverrides.size();
        if (count > 0) {
            moduleOverrides.clear();
            bumpStateVersion();
        }
        return count;
    }

    private static String normalizeOverrideKey(String path) {
        String s = path.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.endsWith(".*") && s.length() > 2) {
            s = s.substring(0, s.length() - 2).trim();
        }
        return s;
    }

    public String customMenuFile() {
        return customMenuFile == null ? "" : customMenuFile;
    }

    public void setCustomMenuFile(String customMenuFile) {
        String next = customMenuFile == null ? "" : customMenuFile.trim();
        if (!next.equals(this.customMenuFile)) {
            this.customMenuFile = next;
            bumpStateVersion();
        }
    }

    public boolean hasCustomMenu() {
        return customMenuFile != null && !customMenuFile.isBlank();
    }

    public boolean hudSnappingDefault() {
        return hudSnappingDefault;
    }

    public void setHudSnappingDefault(boolean hudSnappingDefault) {
        this.hudSnappingDefault = hudSnappingDefault;
    }
}
