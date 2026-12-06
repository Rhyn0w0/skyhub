package dev.skyhub.adapter.mod;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SkyblockerAdapterTest {

    public record FakePositionRule(int relativeX, int relativeY) {}

    public record FakeWidgetConfig(Optional<JsonObject> config, Optional<Object> position) {}

    public static class FakeLayerConfig {
        private final Map<String, Object> widgets = new HashMap<>();

        public Map<String, Object> widgets() {
            return widgets;
        }
    }

    public static class FakeScreenConfig {
        private final FakeLayerConfig hud;

        FakeScreenConfig(FakeLayerConfig hud) {
            this.hud = hud;
        }

        public FakeLayerConfig hud() {
            return hud;
        }
    }

    @SuppressWarnings("unused")
    public static class FakeHudWidget {
        private final String id;
        protected int w = 120;
        protected int h = 40;
        protected int x = 10;
        protected int y = 10;
        protected float scale = 1.0f;

        FakeHudWidget(String id) {
            this.id = id;
        }

        public String getInternalID() { return id; }
        public int getX() { return x; }
        public void setX(int x) { this.x = x; }
        public int getY() { return y; }
        public void setY(int y) { this.y = y; }
        public int getWidth() { return Math.round(w * scale); }
        public int getHeight() { return Math.round(h * scale); }
    }

    public static class FakePositionedWidget {
        public final FakeHudWidget widget;
        public Object rule;

        FakePositionedWidget(FakeHudWidget widget, Object rule) {
            this.widget = widget;
            this.rule = rule;
        }
    }

    @SuppressWarnings("unused")
    public static class FakeLayerBuilder {
        protected FakeLayerConfig config;
        protected final List<FakePositionedWidget> widgets = new ArrayList<>();
        int updateCalls = 0;

        public void update() {
            updateCalls++;
            // Simulate Skyblocker's LayerBuilder.update(): reload widget scale from LayerConfig
            for (FakePositionedWidget pw : widgets) {
                Object wcObj = config.widgets().get(pw.widget.getInternalID());
                if (wcObj instanceof FakeWidgetConfig wc && wc.config().isPresent()) {
                    JsonObject json = wc.config().get();
                    if (json.has("scale")) {
                        pw.widget.scale = json.get("scale").getAsFloat();
                    }
                    wc.position().ifPresent(r -> pw.rule = r);
                }
            }
        }
    }

    public static class FakeScreenBuilder {
        private final FakeLayerBuilder hud = new FakeLayerBuilder();

        public FakeLayerBuilder hud() {
            return hud;
        }
    }

    public static class FakeConfig {
        private final Map<String, FakeScreenConfig> screenConfigs = new HashMap<>();

        public Map<String, FakeScreenConfig> screenConfigs() {
            return screenConfigs;
        }
    }

    @SuppressWarnings("unused")
    public static class FakeWidgetManager {
        public static FakeScreenBuilder SCREEN_BUILDER;
        private static FakeConfig CONFIG;
        static int saveCalls;

        public static void saveConfig() {
            saveCalls++;
        }
    }

    @Test
    void persistsPositionAndScaleForMultipleWidgetsWithoutReverting() {
        FakeWidgetManager.SCREEN_BUILDER = new FakeScreenBuilder();
        FakeWidgetManager.CONFIG = new FakeConfig();
        FakeWidgetManager.saveCalls = 0;

        FakeLayerConfig endHud = new FakeLayerConfig();
        JsonObject zealotJson = new JsonObject();
        zealotJson.addProperty("scale", 1.0f);
        zealotJson.addProperty("customOption", true);
        endHud.widgets().put("zealots", new FakeWidgetConfig(Optional.of(zealotJson), Optional.of(new FakePositionRule(10, 10))));

        JsonObject emanJson = new JsonObject();
        emanJson.addProperty("scale", 1.0f);
        endHud.widgets().put("enderman_slayer", new FakeWidgetConfig(Optional.of(emanJson), Optional.of(new FakePositionRule(10, 60))));

        // Disabled widget should stay disabled (Optional.empty() config)
        endHud.widgets().put("disabled_widget", new FakeWidgetConfig(Optional.empty(), Optional.empty()));

        FakeWidgetManager.CONFIG.screenConfigs().put("the_end", new FakeScreenConfig(endHud));
        FakeWidgetManager.SCREEN_BUILDER.hud().config = endHud;

        FakeHudWidget zealotWidget = new FakeHudWidget("zealots");
        FakeHudWidget emanWidget = new FakeHudWidget("enderman_slayer");
        FakePositionedWidget zealotPw = new FakePositionedWidget(zealotWidget, new FakePositionRule(10, 10));
        FakePositionedWidget emanPw = new FakePositionedWidget(emanWidget, new FakePositionRule(10, 60));
        FakeWidgetManager.SCREEN_BUILDER.hud().widgets.add(zealotPw);
        FakeWidgetManager.SCREEN_BUILDER.hud().widgets.add(emanPw);

        // User moves & shrinks both zealot and enderman slayer widgets
        zealotWidget.setX(220);
        zealotWidget.setY(140);
        zealotWidget.scale = 0.7f;
        SkyblockerAdapter.syncWidgetConfigInMemory(
            FakeWidgetManager.class, zealotWidget, "zealots", 0.7f, new FakePositionRule(220, 140), FakeWidgetConfig.class
        );

        emanWidget.setX(220);
        emanWidget.setY(190);
        emanWidget.scale = 0.65f;
        SkyblockerAdapter.syncWidgetConfigInMemory(
            FakeWidgetManager.class, emanWidget, "enderman_slayer", 0.65f, new FakePositionRule(220, 190), FakeWidgetConfig.class
        );

        // Live PositionedWidget rules updated immediately (prevents mid-drag snap-back)
        assertEquals(new FakePositionRule(220, 140), zealotPw.rule);
        assertEquals(new FakePositionRule(220, 190), emanPw.rule);

        // Flush & save twice (simulating saveAllDirty() calling save() on both dirty widgets)
        SkyblockerAdapter.flushAndSaveWidgetManager(FakeWidgetManager.class);
        SkyblockerAdapter.flushAndSaveWidgetManager(FakeWidgetManager.class);

        assertEquals(2, FakeWidgetManager.SCREEN_BUILDER.hud().updateCalls);
        assertEquals(2, FakeWidgetManager.saveCalls);

        // Both widgets kept their new position, new scale, and existing custom JSON properties
        FakeWidgetConfig savedZealot = (FakeWidgetConfig) endHud.widgets().get("zealots");
        assertEquals(0.7f, savedZealot.config().orElseThrow().get("scale").getAsFloat(), 1e-5f);
        assertTrue(savedZealot.config().orElseThrow().get("customOption").getAsBoolean());
        assertEquals(new FakePositionRule(220, 140), savedZealot.position().orElseThrow());
        assertEquals(0.7f, zealotWidget.scale, 1e-5f);

        FakeWidgetConfig savedEman = (FakeWidgetConfig) endHud.widgets().get("enderman_slayer");
        assertEquals(0.65f, savedEman.config().orElseThrow().get("scale").getAsFloat(), 1e-5f);
        assertEquals(new FakePositionRule(220, 190), savedEman.position().orElseThrow());
        assertEquals(0.65f, emanWidget.scale, 1e-5f);

        // Disabled widget remains disabled
        FakeWidgetConfig disabled = (FakeWidgetConfig) endHud.widgets().get("disabled_widget");
        assertTrue(disabled.config().isEmpty());
    }
}
