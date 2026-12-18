package dev.skyhub.registry;

import dev.uniconfig.api.HudWidget;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AdapterRegistrationTest {
    private final List<String> calls = new ArrayList<>();

    private abstract class Adapter implements ModAdapter {
        public String name() { return getClass().getSimpleName(); }
        public int priority() { return 60; }
        public void collect(AdapterContext ctx) {
            calls.add(name());
            ctx.addHudWidget(HudWidget.builder()
                .id("sample:shared").modId("sample").modName("Sample").name(name())
                .position(() -> 0, () -> 0, x -> {}, y -> {}).build());
        }
    }

    private class Alpha extends Adapter {}
    private class Beta extends Adapter {}
    private class Specific extends Adapter {
        @Override public int priority() { return 10; }
    }

    @Test
    void ordersByPriorityThenClassAndIgnoresRepeatedImplementations() {
        var registry = SkyHubRegistry.create();
        registry.registerAdapter(new Beta());
        registry.registerAdapter(new Alpha());
        registry.registerAdapter(new Alpha());
        assertEquals("Alpha", registry.hudWidgets().getFirst().name());
        assertEquals(List.of("Alpha", "Beta"), calls);

        calls.clear();
        registry.registerAdapter(new Specific());
        assertEquals(1, registry.hudWidgets().size());
        assertEquals("Specific", registry.hudWidgets().getFirst().name());
        assertEquals(List.of("Specific", "Alpha", "Beta"), calls);
        registry.clearAdapters();
        assertTrue(registry.mods().isEmpty());
    }

    @Test
    void brokenOptionalIntegrationDoesNotStopOtherAdapters() {
        var registry = SkyHubRegistry.create();
        registry.registerAdapter(new Specific() {
            @Override public String name() { throw new IllegalStateException(); }
            @Override public void collect(AdapterContext ctx) { throw new NoClassDefFoundError("optional"); }
        });
        registry.registerAdapter(new Beta());
        assertEquals("Beta", registry.hudWidgets().getFirst().name());
    }
}
