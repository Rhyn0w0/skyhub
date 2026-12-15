package dev.skyhub.registry;

import dev.skyhub.model.ModCatalog;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.UnifiedRegistry;

import java.util.Comparator;

public final class SkyHubRegistry {
    private SkyHubRegistry() {}

    public static final UnifiedRegistry INSTANCE = create();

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
