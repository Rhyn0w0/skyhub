package dev.skyhub.adapter.mod;

import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModEntry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SboAdapterTest {

    enum FakeMode {
        OFF("Off"),
        COMPACT("Compact View"),
        DETAILED("§aDetailed");

        private final String label;
        FakeMode(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    @SuppressWarnings("unused")
    static class TitleSub {
        public String getTitle() { return "§bBurrow Display"; }
    }

    @SuppressWarnings("unused")
    static class LegacyNameSub {
        public String getName() { return "Legacy Sub"; }
    }

    @SuppressWarnings("unused")
    static class OptionEntry {
        private final String id = "display_mode";
        private final String name = "Display Mode";
        private final String description = "Controls overlay style";
        private FakeMode value = FakeMode.OFF;
        private final Object sub;

        OptionEntry(Object sub) {
            this.sub = sub;
        }

        public String getId() { return id; }
        public String getName() { return name; }
        public String getDescription() { return description; }
        public List<FakeMode> getConstants() { return List.of(FakeMode.values()); }
        public FakeMode getValue() { return value; }
        public FakeMode getDefault() { return FakeMode.OFF; }
        public void set(Object v) { this.value = (FakeMode) v; }
    }

    @Test
    void indexesOptionEntryAndReadsSubTitle() {
        AdapterContext ctx = new AdapterContext();
        ModEntry mod = new ModEntry("sbo", "SBO", "0.8.1-beta.3");
        ctx.mods().put("sbo", mod);

        AtomicInteger saves = new AtomicInteger();
        OptionEntry entry = new OptionEntry(new TitleSub());
        SboAdapter adapter = new SboAdapter();

        assertTrue(adapter.collectEntry(ctx, mod, "Trackers", "", entry, saves::incrementAndGet));
        assertEquals(1, ctx.settings().size());

        SettingEntry setting = ctx.settings().getFirst();
        assertEquals(SettingType.ENUM, setting.type());
        assertEquals("Trackers", setting.category());
        assertEquals("Burrow Display", setting.subcategory());
        assertEquals(List.of("Off", "Compact View", "Detailed"), setting.enumLabels());
        assertEquals("Off", setting.formattedValue());

        setting.cycleEnum(1);
        assertEquals(FakeMode.COMPACT, entry.getValue());
        assertEquals(1, saves.get());
    }

    @SuppressWarnings("unused")
    static class LegacySaveConfig {
        int calls;
        public void save() { calls++; }
    }

    @SuppressWarnings("unused")
    static class AutosaveParamConfig {
        int calls;
        Boolean lastAutosave;
        public void save(boolean autosave) {
            calls++;
            lastAutosave = autosave;
        }
    }

    @Test
    void fallsBackToLegacySubGetName() {
        AdapterContext ctx = new AdapterContext();
        ModEntry mod = new ModEntry("sbo", "SBO", "0.8.1-beta.1");
        ctx.mods().put("sbo", mod);

        OptionEntry entry = new OptionEntry(new LegacyNameSub());
        SboAdapter adapter = new SboAdapter();

        assertTrue(adapter.collectEntry(ctx, mod, "General", "", entry, () -> {}));
        assertEquals("Legacy Sub", ctx.settings().getFirst().subcategory());
    }

    @Test
    void saveConfigSupportsBothLegacyAndBeta9Signatures() {
        LegacySaveConfig legacy = new LegacySaveConfig();
        SboAdapter.saveConfig(legacy);
        assertEquals(1, legacy.calls);

        AutosaveParamConfig modern = new AutosaveParamConfig();
        SboAdapter.saveConfig(modern);
        assertEquals(1, modern.calls);
        assertEquals(Boolean.TRUE, modern.lastAutosave);
    }
}
