package dev.skyhub.adapter.framework;

import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModEntry;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class FrameworkFallbackAdaptersTest {

    @SuppressWarnings("unused")
    static class FakeBinding<T> {
        private T value;
        private final T def;

        FakeBinding(T value) {
            this.value = value;
            this.def = value;
        }

        public T getValue() { return value; }
        public void setValue(T v) { this.value = v; }
        public T defaultValue() { return def; }
    }

    @SuppressWarnings("unused")
    static class FakeSliderController {
        public double min() { return 1.0; }
        public double max() { return 50.0; }
        public double interval() { return 1.0; }
    }

    @SuppressWarnings("unused")
    static class FakeYaclOption {
        private final String name;
        private final FakeBinding<?> binding;
        private final Object controller;

        FakeYaclOption(String name, FakeBinding<?> binding, Object controller) {
            this.name = name;
            this.binding = binding;
            this.controller = controller;
        }

        public String name() { return name; }
        public Object description() { return null; }
        public FakeBinding<?> binding() { return binding; }
        public Object controller() { return controller; }
        public boolean available() { return true; }
    }

    @SuppressWarnings("unused")
    static class FakeYaclGroup {
        private final String name;
        private final List<FakeYaclOption> options;

        FakeYaclGroup(String name, List<FakeYaclOption> options) {
            this.name = name;
            this.options = options;
        }

        public String name() { return name; }
        public List<FakeYaclOption> options() { return options; }
    }

    @SuppressWarnings("unused")
    static class FakeYaclCategory {
        private final String name;
        private final List<FakeYaclGroup> groups;

        FakeYaclCategory(String name, List<FakeYaclGroup> groups) {
            this.name = name;
            this.groups = groups;
        }

        public String name() { return name; }
        public List<FakeYaclGroup> groups() { return groups; }
    }

    @SuppressWarnings("unused")
    static class FakeYaclConfig {
        private final List<FakeYaclCategory> categories;

        FakeYaclConfig(List<FakeYaclCategory> categories) {
            this.categories = categories;
        }

        public List<FakeYaclCategory> categories() { return categories; }
    }

    @SuppressWarnings("unused")
    static class FakeClothConfig {
        boolean compactAlerts = true;
        int maxLines = 10;
    }

    @SuppressWarnings("unused")
    static class FakeOwoKey {
        private final String[] path;
        FakeOwoKey(String... path) { this.path = path; }
        public String asString() { return String.join(".", path); }
        public String name() { return path[path.length - 1]; }
        public String[] path() { return path; }
    }

    @SuppressWarnings("unused")
    static class FakeOwoOption<T> {
        private final FakeOwoKey key;
        private final Class<T> clazz;
        private T value;
        private final T def;

        FakeOwoOption(FakeOwoKey key, Class<T> clazz, T value) {
            this.key = key;
            this.clazz = clazz;
            this.value = value;
            this.def = value;
        }

        public FakeOwoKey key() { return key; }
        public Class<T> clazz() { return clazz; }
        public T value() { return value; }
        public void set(T v) { this.value = v; }
        public T defaultValue() { return def; }
    }

    @SuppressWarnings("unused")
    static class FakeOwoWrapper {
        private final Map<Object, Object> options;
        FakeOwoWrapper(Map<Object, Object> options) { this.options = options; }
        public Map<Object, Object> allOptions() { return options; }
    }

    @Test
    void yaclAdapterIndexesCategoriesAndWritesBack() {
        AdapterContext ctx = new AdapterContext();
        ModEntry mod = new ModEntry("btrbz", "BtrBz", "0.16.0");
        ctx.mods().put("btrbz", mod);

        var binding = new FakeBinding<>(15);
        var opt = new FakeYaclOption("Refresh Rate", binding, new FakeSliderController());
        var cfg = new FakeYaclConfig(List.of(new FakeYaclCategory("Bazaar", List.of(new FakeYaclGroup("Alerts", List.of(opt))))));
        AtomicInteger saves = new AtomicInteger();

        int added = new YaclAdapter().collectYaclConfig(ctx, mod, cfg, saves::incrementAndGet);
        assertEquals(1, added);
        var setting = ctx.settings().getFirst();
        assertEquals(SettingType.INT, setting.type());
        assertEquals(1.0, setting.min());
        assertEquals(50.0, setting.max());
        assertTrue(setting.setNumeric(25));
        assertEquals(25, binding.getValue());
        assertEquals(1, saves.get());
    }

    @Test
    void clothConfigAdapterIndexesFieldsAndWritesBack() {
        AdapterContext ctx = new AdapterContext();
        ModEntry mod = new ModEntry("samplecloth", "SampleCloth", "1.0.0");
        ctx.mods().put("samplecloth", mod);

        FakeClothConfig cfg = new FakeClothConfig();
        AtomicInteger saves = new AtomicInteger();
        int added = new ClothConfigAdapter().collectObject(
            ctx, mod, cfg, "General", "", Collections.newSetFromMap(new IdentityHashMap<>()), saves::incrementAndGet, 0
        );
        assertEquals(2, added);
        assertTrue(ctx.settings().getFirst().toggle());
        assertFalse(cfg.compactAlerts);
        assertEquals(1, saves.get());
    }

    @Test
    void owoAdapterIndexesOptionsAndWritesBack() {
        AdapterContext ctx = new AdapterContext();
        ModEntry mod = new ModEntry("sampleowo", "SampleOwo", "1.0.0");
        ctx.mods().put("sampleowo", mod);

        var opt = new FakeOwoOption<>(new FakeOwoKey("display", "showOverlay"), Boolean.class, true);
        var wrapper = new FakeOwoWrapper(Map.of(opt.key(), opt));
        AtomicInteger saves = new AtomicInteger();

        int added = new OwoConfigAdapter().collectWrapper(ctx, mod, wrapper, saves::incrementAndGet);
        assertEquals(1, added);
        var setting = ctx.settings().getFirst();
        assertEquals("Display", setting.category());
        assertTrue(setting.toggle());
        assertFalse(opt.value());
        assertEquals(1, saves.get());
    }
}
