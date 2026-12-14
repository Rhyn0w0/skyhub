package dev.skyhub.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.skyhub.SkyHubClient;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Lightweight persisted preferences for SkyHub itself (stored in config/skyhub.json).
 * Never duplicates other mods' settings — only stores SkyHub's own UI preferences.
 */
public final class SkyHubConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static SkyHubConfig instance = new SkyHubConfig();

    /** Mod IDs explicitly toggled OFF in SkyHub Mods (all other discovered mods are enabled by default). */
    private Set<String> disabledMods = new LinkedHashSet<>();
    /** Mod IDs starred as favorites in SkyHub Mods (pinned to the top of mod lists). */
    private Set<String> favoriteMods = new LinkedHashSet<>();
    /** Optional custom menu file name inside config/skyhub/menus/ (blank = bundled Default layout). */
    private String customMenuFile = "";
    private boolean hudSnappingDefault = true;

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
            return;
        }
        try {
            String json = Files.readString(path);
            instance = fromJson(json);
        } catch (Throwable t) {
            SkyHubClient.LOGGER.warn("[SkyHub] Could not read skyhub.json, using defaults: {}", t.toString());
            instance = new SkyHubConfig();
        }
    }

    static SkyHubConfig fromJson(String json) {
        SkyHubConfig loaded = GSON.fromJson(json, SkyHubConfig.class);
        if (loaded == null) {
            return new SkyHubConfig();
        }
        loaded.disabledMods = sanitizeIdSet(loaded.disabledMods);
        loaded.favoriteMods = sanitizeIdSet(loaded.favoriteMods);
        if (loaded.customMenuFile == null) {
            loaded.customMenuFile = "";
        }
        return loaded;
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
        return !disabledMods.contains(modId);
    }

    public void setModEnabled(String modId, boolean enabled) {
        if (modId == null || modId.isBlank()) return;
        if (enabled) {
            disabledMods.remove(modId);
        } else {
            disabledMods.add(modId);
        }
    }

    public boolean toggleModEnabled(String modId) {
        boolean next = !isModEnabled(modId);
        setModEnabled(modId, next);
        return next;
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
    }

    public boolean toggleModFavorite(String modId) {
        boolean next = !isModFavorite(modId);
        setModFavorite(modId, next);
        return next;
    }

    public Set<String> favoriteMods() {
        return Collections.unmodifiableSet(favoriteMods);
    }

    public String customMenuFile() {
        return customMenuFile == null ? "" : customMenuFile;
    }

    public void setCustomMenuFile(String customMenuFile) {
        this.customMenuFile = customMenuFile == null ? "" : customMenuFile.trim();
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
