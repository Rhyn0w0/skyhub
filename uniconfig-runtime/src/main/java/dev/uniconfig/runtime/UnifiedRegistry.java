package dev.uniconfig.runtime;

import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Central registry that runs all framework, mod-specific, and fallback adapters
 * inside strict crash-proof isolation boundaries and serves normalized entries
 * to the Unified Search Hub and Unified HUD Canvas.
 */
public final class UnifiedRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger(UnifiedRegistry.class);
    private final Comparator<ModEntry> order;
    private final Consumer<ModEntry> initializeMod;

    private record Registration(String owner, String id, int priority, ModAdapter adapter) {}

    private final List<Registration> adapters = new ArrayList<>();
    private List<ModEntry> mods = List.of();
    private Map<String, ModEntry> modsById = Map.of();
    private List<SettingEntry> settings = List.of();
    private List<HudWidget> hudWidgets = List.of();
    private int indexedNativeConfigs = -1;

    public UnifiedRegistry(Comparator<ModEntry> order, Consumer<ModEntry> initializeMod) {
        this.order = order;
        this.initializeMod = initializeMod;
    }

    public void discoverAdapters() {
        clearAdapters();
        var containers = FabricLoader.getInstance().getEntrypointContainers("uniconfig:adapter", ModAdapter.class);
        for (var container : containers) {
            String owner = container.getProvider().getMetadata().getId();
            loadAdapter(owner, container::getEntrypoint);
        }
        LOGGER.info("Discovered {} UniConfig adapters", adapters.size());
        for (Registration adapter : adapters) {
            LOGGER.debug("Adapter {} from {} at priority {}", adapter.id(), adapter.owner(), adapter.priority());
        }
    }

    void loadAdapter(String owner, Supplier<ModAdapter> factory) {
        try {
            registerAdapter(owner, factory.get());
        } catch (VirtualMachineError fatal) {
            throw fatal;
        } catch (Throwable failure) {
            LOGGER.warn("Failed to load UniConfig adapter from {}", owner, failure);
        }
    }

    public void registerAdapter(ModAdapter adapter) {
        registerAdapter("programmatic", adapter);
    }

    private void registerAdapter(String owner, ModAdapter adapter) {
        String id = adapter.getClass().getName();
        if (adapters.stream().anyMatch(existing -> existing.id().equals(id))) {
            LOGGER.warn("Ignoring duplicate adapter {} from {}", id, owner);
            return;
        }
        adapters.add(new Registration(owner, id, adapter.priority(), adapter));
        adapters.sort(Comparator.comparingInt(Registration::priority).thenComparing(Registration::id));
        indexedNativeConfigs = -1;
    }

    public void clearAdapters() {
        adapters.clear();
        indexedNativeConfigs = -1;
    }

    public void ensureInitialized() {
        if (indexedNativeConfigs != UniConfig.registrationCount()) {
            refresh();
        }
    }

    public void refresh() {
        long start = System.currentTimeMillis();
        AdapterContext ctx = new AdapterContext(initializeMod);
        int nativeCount = UniConfig.registrationCount();
        UniConfig.collect(ctx);

        for (Registration registration : adapters) {
            try {
                registration.adapter().collect(ctx);
            } catch (VirtualMachineError fatal) {
                throw fatal;
            } catch (Throwable failure) {
                LOGGER.warn("Adapter {} from {} failed during collection", registration.id(), registration.owner(), failure);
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
        this.indexedNativeConfigs = nativeCount;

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
