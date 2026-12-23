package dev.skyhub.adapter.mod;

import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModEntry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FeeshAdapterTest {

    enum FakeAlignment { LEFT, CENTER, RIGHT }

    @SuppressWarnings("unused")
    static class FakeSettingsFn {
        boolean enabled = true;
        public Boolean invoke() { return enabled; }
    }

    @SuppressWarnings("unused")
    static class FakeFeeshGui {
        private final String key;
        private int x = 15;
        private int y = 25;
        private float scale = 1.0f;
        private final FakeAlignment alignment = FakeAlignment.LEFT;
        private final FakeSettingsFn settingsKey = new FakeSettingsFn();

        FakeFeeshGui(String key) { this.key = key; }

        public String getCoordsDataKey() { return key; }
        public int getX() { return x; }
        public FakeFeeshGui setX(int x) { this.x = x; return this; }
        public int getY() { return y; }
        public FakeFeeshGui setY(int y) { this.y = y; return this; }
        public float getScale() { return scale; }
        public FakeFeeshGui setScale(float scale) { this.scale = scale; return this; }
        public FakeAlignment getAlignment() { return alignment; }
        public FakeSettingsFn getSettingsKey() { return settingsKey; }
        public List<String> getSampleLines() { return List.of("§bFishing Profit", "§7Total: §612.4M"); }
    }

    @SuppressWarnings("unused")
    static class FakePersistentDataManager {
        String lastKey;
        int lastX, lastY;
        float lastScale;
        Object lastAlignment;

        public void updateOverlayCoordsData(String key, int x, int y, float scale, Object alignment) {
            this.lastKey = key;
            this.lastX = x;
            this.lastY = y;
            this.lastScale = scale;
            this.lastAlignment = alignment;
        }
    }

    @Test
    void indexesFeeshHudOverlaysAndPersistsViaPersistentDataManager() {
        AdapterContext ctx = new AdapterContext();
        ModEntry mod = new ModEntry("feesh", "Feesh", "1.21.0");
        ctx.mods().put("feesh", mod);

        FakeFeeshGui gui = new FakeFeeshGui("fishingProfitTracker");
        FakePersistentDataManager pdm = new FakePersistentDataManager();

        int added = new FeeshAdapter().collectGuis(ctx, mod, List.of(gui), pdm);
        assertEquals(1, added);

        var widget = ctx.hudWidgets().getFirst();
        assertEquals("Fishing Profit Tracker", widget.name());
        assertTrue(widget.isEnabled());

        widget.setPosition(180, 90);
        widget.setScale(0.8);
        widget.save();

        assertEquals("fishingProfitTracker", pdm.lastKey);
        assertEquals(180, pdm.lastX);
        assertEquals(90, pdm.lastY);
        assertEquals(0.8f, pdm.lastScale, 1e-5f);
        assertEquals(FakeAlignment.LEFT, pdm.lastAlignment);
    }
}
