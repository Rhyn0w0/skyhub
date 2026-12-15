package dev.skyhub.registry;

import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SkyHubRegistryTest {
    @Test
    void appliesSkyHubDefaultsOnlyToTheHostRegistry() {
        assertNull(new AdapterContext().getOrCreateMod("skyhanni").nativeConfigCommand());
        var registry = SkyHubRegistry.create();
        registry.registerAdapter(new ModAdapter() {
            public String name() { return "Example"; }
            public int priority() { return 10; }
            public void collect(AdapterContext context) {
                context.getOrCreateMod("odin");
                context.getOrCreateMod("skyhanni");
            }
        });

        assertEquals("skyhanni", registry.mods().getFirst().modId());
        assertEquals("sh", registry.mod("skyhanni").nativeConfigCommand());
        assertEquals("shgui", registry.mod("skyhanni").nativeHudCommand());
    }
}
