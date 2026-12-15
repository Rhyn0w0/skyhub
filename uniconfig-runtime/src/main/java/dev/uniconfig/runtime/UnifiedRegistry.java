package dev.uniconfig.runtime;

import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Central registry that runs all framework, mod-specific, and fallback adapters
 * inside strict crash-proof isolation boundaries and serves normalized entries
 * to the Unified Search Hub and Unified HUD Canvas.
 */
public final class UnifiedRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger(UnifiedRegistry.class);
    private final Comparator<ModEntry> order;
    private final Consumer<ModEntry> initializeMod;

    private final List<ModAdapter> adapters = new ArrayList<>();
    private List<ModEntry> mods = List.of();
    private Map<String, ModEntry> modsById = Map.of();
    private List<SettingEntry> settings = List.of();
    private List<HudWidget> hudWidgets = List.of();
    private boolean initialized = false;

    public UnifiedRegistry(Comparator<ModEntry> order, Consumer<ModEntry> initializeMod) {
        this.order = order;
        this.initializeMod = initializeMod;
    }

    public void registerAdapter(ModAdapter adapter) {
        adapters.add(adapter);
        adapters.sort(Comparator.comparingInt(ModAdapter::priority));
    }

    public void clearAdapters() {
        adapters.clear();
    }

    public void ensureInitialized() {
        if (!initialized) {
            refresh();
        }
    }

    public void refresh() {
        long start = System.currentTimeMillis();
        AdapterContext ctx = new AdapterContext(initializeMod);

        for (ModAdapter adapter : adapters) {
            try {
                adapter.collect(ctx);
            } catch (Throwable t) {
                LOGGER.warn("Adapter '{}' threw unexpectedly and was isolated: {}",
                    adapter.name(), t.toString());
            }
        }

        // Compute per-mod counts
        Map<String, Integer> settingCounts = new HashMap<>();
        for (SettingEntry s : ctx.settings()) {
            settingCounts.merge(s.modId(), 1, Integer::sum);
        }
        Map<String, Integer> hudCounts = new HashMap<>();
        for (HudWidget w : ctx.hudWidgets()) {
            hudCounts.merge(w.modId(), 1, Integer::sum);
        }

        List<ModEntry> modList = new ArrayList<>(ctx.mods().values());
        for (ModEntry m : modList) {
            m.setSettingCount(settingCounts.getOrDefault(m.modId(), 0));
            m.setHudWidgetCount(hudCounts.getOrDefault(m.modId(), 0));
        }

        modList.sort(order);

        Map<String, ModEntry> byId = new HashMap<>();
        for (ModEntry m : modList) {
            byId.put(m.modId(), m);
        }

        this.mods = List.copyOf(modList);
        this.modsById = Map.copyOf(byId);
        this.settings = List.copyOf(ctx.settings());
        this.hudWidgets = List.copyOf(ctx.hudWidgets());
        this.initialized = true;

        long elapsed = System.currentTimeMillis() - start;
        LOGGER.info(
            "Indexed {} settings and {} HUD widgets across {} mods in {} ms",
            this.settings.size(), this.hudWidgets.size(), this.mods.size(), elapsed
        );
    }

    public List<ModEntry> mods() {
        ensureInitialized();
        return mods;
    }

    public ModEntry mod(String modId) {
        ensureInitialized();
        return modsById.get(modId);
    }

    public List<SettingEntry> settings() {
        ensureInitialized();
        return settings;
    }

    public List<HudWidget> hudWidgets() {
        ensureInitialized();
        return hudWidgets;
    }
}
