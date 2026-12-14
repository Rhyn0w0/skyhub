package dev.skyhub.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.skyhub.SkyHubClient;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Lightweight persisted preferences for SkyHub itself (stored in config/skyhub.json).
 * Never duplicates other mods' settings — only stores SkyHub's own UI preferences.
 */
public final class SkyHubConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static SkyHubConfig instance = new SkyHubConfig();

    private boolean onlySkyBlockMods = true;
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
            SkyHubConfig loaded = GSON.fromJson(json, SkyHubConfig.class);
            if (loaded != null) {
                instance = loaded;
            }
        } catch (Throwable t) {
            SkyHubClient.LOGGER.warn("[SkyHub] Could not read skyhub.json, using defaults: {}", t.toString());
            instance = new SkyHubConfig();
        }
    }

    public static void save() {
        try {
            Path path = configPath();
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(instance));
        } catch (Throwable t) {
            SkyHubClient.LOGGER.warn("[SkyHub] Could not save skyhub.json: {}", t.toString());
        }
    }

    public boolean onlySkyBlockMods() {
        return onlySkyBlockMods;
    }

    public void setOnlySkyBlockMods(boolean onlySkyBlockMods) {
        this.onlySkyBlockMods = onlySkyBlockMods;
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
