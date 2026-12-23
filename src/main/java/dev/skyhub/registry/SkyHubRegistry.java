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

import java.util.Comparator;
import java.util.List;
import java.util.Map;

public final class SkyHubRegistry {
    private SkyHubRegistry() {}

    public static final UnifiedRegistry INSTANCE = create();

    // UniConfig publishes new immutable lists on refresh. Reuse the indexes while those snapshots are current.
    private static List<SettingEntry> indexedSettings;
    private static List<HudWidget> indexedWidgets;
    private static FuzzySearchIndex settingsIndex;
    private static HudSearchIndex hudIndex;
    private static List<SettingEntry> indexedModuleSettings;
    private static List<HudWidget> indexedModuleWidgets;
    private static List<ConfigModule> autoModules = List.of();
    private static Map<String, ConfigModule> autoModulesByHudId = Map.of();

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
     * Builds a lookup from {@link HudWidget#id()} to its owning {@link ConfigModule},
     * preferring explicit/evaluated modules from the active menu layout before falling back
     * to auto-synthesized modules.
     */
    public static Map<String, ConfigModule> modulesByHudId() {
        SkyHubConfig cfg = SkyHubConfig.get();
        CustomMenuManager.LoadedMenu custom = cfg.hasCustomMenu()
            ? CustomMenuManager.getInstance().findByFileName(cfg.customMenuFile())
            : null;
        CustomMenuLayout base = custom != null ? custom.layout() : CustomMenuManager.defaultLayout();
        CustomMenuLayout effective = CustomMenuManager.applyOverrides(base, cfg.moduleOverrides());

        List<SettingEntry> enabledSettings = INSTANCE.settings().stream()
            .filter(s -> cfg.isModEnabled(s.modId()))
            .toList();
        List<HudWidget> enabledHuds = INSTANCE.hudWidgets().stream()
            .filter(w -> cfg.isModEnabled(w.modId()))
            .toList();

        ensureAutoModulesCurrent();
        var combined = new java.util.LinkedHashMap<String, ConfigModule>(autoModulesByHudId);

        if (effective != null && effective.hasContent()) {
            CustomMenuManager.EvaluationResult eval = CustomMenuManager.evaluateFull(
                effective, enabledSettings, List.of(), enabledHuds, CustomMenuManager.isDebugLaunch()
            );
            combined.putAll(eval.modulesByHudId());
        }
        return Map.copyOf(combined);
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
