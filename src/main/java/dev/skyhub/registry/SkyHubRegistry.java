package dev.skyhub.registry;

import dev.skyhub.config.CustomMenuLayout;
import dev.skyhub.config.CustomMenuManager;
import dev.skyhub.config.SkyHubConfig;
import dev.skyhub.model.ModCatalog;
import dev.skyhub.model.ModuleLinker;
import dev.uniconfig.api.ConfigModule;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.UnifiedRegistry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SkyHubRegistry {
    private SkyHubRegistry() {}

    public static final UnifiedRegistry INSTANCE = create();

    public record EvaluatedMenuSnapshot(
        CustomMenuManager.LoadedMenu activeCustomMenu,
        List<ModEntry> visibleMods,
        List<SettingEntry> enabledSettings,
        List<HudWidget> enabledHuds,
        CustomMenuManager.EvaluationResult evaluation,
        Map<String, ConfigModule> modulesByHudId
    ) {}

    // UniConfig publishes new immutable lists on refresh. Reuse the indexes while those snapshots are current.
    private static List<SettingEntry> indexedSettings;
    private static List<HudWidget> indexedWidgets;
    private static FuzzySearchIndex settingsIndex;
    private static HudSearchIndex hudIndex;
    private static List<SettingEntry> indexedModuleSettings;
    private static List<HudWidget> indexedModuleWidgets;
    private static List<ConfigModule> autoModules = List.of();
    private static Map<String, ConfigModule> autoModulesByHudId = Map.of();

    // Cached menu evaluation invalidated only when registry snapshots, custom menus, or SkyHubConfig change.
    private static List<SettingEntry> evalSettingsSnapshot;
    private static List<ModEntry> evalModsSnapshot;
    private static List<HudWidget> evalHudsSnapshot;
    private static int evalMenuGeneration = -1;
    private static long evalConfigVersion = Long.MIN_VALUE;
    private static EvaluatedMenuSnapshot cachedMenuSnapshot;

    public static FuzzySearchIndex settingsIndex() {
        var settings = INSTANCE.settings();
        if (settings != indexedSettings) {
            settingsIndex = new FuzzySearchIndex(settings);
            indexedSettings = settings;
        }
        return settingsIndex;
    }

    public static HudSearchIndex hudIndex() {
        var widgets = INSTANCE.hudWidgets();
        if (widgets != indexedWidgets) {
            hudIndex = new HudSearchIndex(widgets);
            indexedWidgets = widgets;
        }
        return hudIndex;
    }

    public static List<ConfigModule> autoModules() {
        ensureAutoModulesCurrent();
        return autoModules;
    }

    /**
     * Returns the cached evaluated menu layout, visible mods, enabled settings/HUDs,
     * and HUD-to-module lookup, recomputing only when registry snapshots, custom menus,
     * or {@link SkyHubConfig} preferences have changed.
     */
    public static EvaluatedMenuSnapshot evaluatedMenu() {
        List<SettingEntry> allSettings = INSTANCE.settings();
        List<ModEntry> allMods = INSTANCE.mods();
        List<HudWidget> allHuds = INSTANCE.hudWidgets();
        CustomMenuManager menuManager = CustomMenuManager.getInstance();
        menuManager.ensureInitialized();
        int menuGen = menuManager.generation();
        long cfgVer = SkyHubConfig.stateVersion();

        if (cachedMenuSnapshot != null
            && allSettings == evalSettingsSnapshot
            && allMods == evalModsSnapshot
            && allHuds == evalHudsSnapshot
            && menuGen == evalMenuGeneration
            && cfgVer == evalConfigVersion) {
            return cachedMenuSnapshot;
        }

        SkyHubConfig cfg = SkyHubConfig.get();
        CustomMenuManager.LoadedMenu activeCustomMenu = cfg.hasCustomMenu()
            ? menuManager.findByFileName(cfg.customMenuFile())
            : null;

        List<ModEntry> visibleMods = new ArrayList<>();
        for (ModEntry m : allMods) {
            if (cfg.isModEnabled(m.modId())) {
                visibleMods.add(m);
            }
        }
        visibleMods.sort(Comparator
            .comparing((ModEntry m) -> !cfg.isModFavorite(m.modId()))
            .thenComparing((ModEntry m) -> m.settingCount() == 0 && m.hudWidgetCount() == 0)
            .thenComparingInt(m -> ModCatalog.sortPriority(m.modId()))
            .thenComparing(ModEntry::displayName, String.CASE_INSENSITIVE_ORDER));
        List<ModEntry> immutableVisibleMods = List.copyOf(visibleMods);

        List<SettingEntry> enabledSettings = new ArrayList<>(allSettings.size());
        for (SettingEntry s : allSettings) {
            if (cfg.isModEnabled(s.modId())) {
                enabledSettings.add(s);
            }
        }
        List<SettingEntry> immutableEnabledSettings = List.copyOf(enabledSettings);

        List<HudWidget> enabledHuds = new ArrayList<>(allHuds.size());
        for (HudWidget w : allHuds) {
            if (cfg.isModEnabled(w.modId())) {
                enabledHuds.add(w);
            }
        }
        List<HudWidget> immutableEnabledHuds = List.copyOf(enabledHuds);

        CustomMenuLayout base = activeCustomMenu != null ? activeCustomMenu.layout() : CustomMenuManager.defaultLayout();
        CustomMenuLayout effective = CustomMenuManager.applyOverrides(base, cfg.moduleOverrides());
        CustomMenuManager.EvaluationResult eval = (effective != null && effective.hasContent())
            ? CustomMenuManager.evaluateFull(
                effective, immutableEnabledSettings, immutableVisibleMods, immutableEnabledHuds, CustomMenuManager.isDebugLaunch()
            )
            : CustomMenuManager.EvaluationResult.EMPTY;

        ensureAutoModulesCurrent();
        Map<String, ConfigModule> combined = new LinkedHashMap<>(autoModulesByHudId);
        combined.putAll(eval.modulesByHudId());

        EvaluatedMenuSnapshot snapshot = new EvaluatedMenuSnapshot(
            activeCustomMenu,
            immutableVisibleMods,
            immutableEnabledSettings,
            immutableEnabledHuds,
            eval,
            Map.copyOf(combined)
        );

        evalSettingsSnapshot = allSettings;
        evalModsSnapshot = allMods;
        evalHudsSnapshot = allHuds;
        evalMenuGeneration = menuGen;
        evalConfigVersion = cfgVer;
        cachedMenuSnapshot = snapshot;
        return snapshot;
    }

    /**
     * Builds a lookup from {@link HudWidget#id()} to its owning {@link ConfigModule},
     * preferring explicit/evaluated modules from the active menu layout before falling back
     * to auto-synthesized modules.
     */
    public static Map<String, ConfigModule> modulesByHudId() {
        return evaluatedMenu().modulesByHudId();
    }

    /**
     * Resolves the {@link ConfigModule} linked to {@code widget}.
     */
    public static ConfigModule moduleForHud(HudWidget widget) {
        return widget == null ? null : modulesByHudId().get(widget.id());
    }

    private static void ensureAutoModulesCurrent() {
        var settings = INSTANCE.settings();
        var widgets = INSTANCE.hudWidgets();
        if (settings != indexedModuleSettings || widgets != indexedModuleWidgets) {
            autoModules = ModuleLinker.synthesizeModules(settings, widgets);
            autoModulesByHudId = ModuleLinker.indexByHudId(autoModules);
            indexedModuleSettings = settings;
            indexedModuleWidgets = widgets;
        }
    }

    static UnifiedRegistry create() {
        return new UnifiedRegistry(
            Comparator.comparing((ModEntry mod) -> mod.settingCount() == 0 && mod.hudWidgetCount() == 0)
                .thenComparingInt(mod -> ModCatalog.sortPriority(mod.modId()))
                .thenComparing(ModEntry::displayName, String.CASE_INSENSITIVE_ORDER),
            mod -> {
                mod.setNativeConfigCommandIfAbsent(ModCatalog.nativeConfigCommand(mod.modId()));
                mod.setNativeHudCommandIfAbsent(ModCatalog.nativeHudCommand(mod.modId()));
            }
        );
    }
}
