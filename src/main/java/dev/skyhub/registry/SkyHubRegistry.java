package dev.skyhub.registry;

import dev.skyhub.model.ModCatalog;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.UnifiedRegistry;

import java.util.Comparator;
import java.util.List;

public final class SkyHubRegistry {
    private SkyHubRegistry() {}

    public static final UnifiedRegistry INSTANCE = create();

    // UniConfig publishes new immutable lists on refresh. Reuse the indexes while those snapshots are current.
    private static List<SettingEntry> indexedSettings;
    private static List<HudWidget> indexedWidgets;
    private static FuzzySearchIndex settingsIndex;
    private static HudSearchIndex hudIndex;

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
