package dev.uniconfig.runtime;

import org.junit.jupiter.api.Test;

import java.util.Comparator;

import static org.junit.jupiter.api.Assertions.*;

class AdapterDiscoveryTest {
    @Test
    void skipsInvalidEntrypointsAndAllowsTheNextProviderToLoad() {
        var registry = new UnifiedRegistry(Comparator.comparing(ModEntry::modId), mod -> {});
        registry.loadAdapter("missing", () -> { throw new NoClassDefFoundError(); });
        registry.loadAdapter("null", () -> null);
        registry.loadAdapter("bad_priority", () -> new ModAdapter() {
            public String name() { return "Broken"; }
            public int priority() { throw new AssertionError(); }
            public void collect(AdapterContext ctx) { fail(); }
        });
        registry.loadAdapter("valid", () -> new ModAdapter() {
            public String name() { return "Valid"; }
            public int priority() { return 50; }
            public void collect(AdapterContext ctx) { ctx.getOrCreateMod("valid"); }
        });
        assertEquals("valid", registry.mods().getFirst().modId());
    }
}
