package dev.uniconfig.runtime;

import com.google.gson.JsonParser;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class NativeConfigTest {
    @TempDir Path directory;

    enum RenderMode {
        FAST,
        FANCY_GLOW,
        CUSTOM {
            @Override public String toString() { return "custom-body"; }
        }
    }

    private NativeConfig open() {
        return new NativeConfig(directory, "sample", "Sample");
    }

    private static SettingEntry find(AdapterContext context, String id) {
        return context.settings().stream()
            .filter(entry -> entry.id().equals(id))
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing setting " + id));
    }

    @Test
    void bothEditorsShareLiveValuesAndPersistAcrossRestarts() {
        var config = open();
        var widget = config.hud("timer", "Timer", 12, 18, 1, () -> 80, () -> 20);
        config.finish();
        var context = new AdapterContext();
        config.collect(context);
        var x = find(context, "sample:timer.x");
        assertTrue(x.setNumeric(25));
        assertEquals(25, widget.getX());
        widget.setPosition(42, 65);
        widget.setEnabled(false);
        widget.setScale(1.75);
        assertEquals(42, x.getValue());
        widget.save();

        var restored = open().hud("timer", "Timer", 12, 18, 1, () -> 80, () -> 20);
        assertEquals(42, restored.getX());
        assertEquals(65, restored.getY());
        assertFalse(restored.isEnabled());
        assertEquals(1.75, restored.getScale());
        restored.reset();
        restored.save();
        assertEquals(12, restored.getX());
        assertTrue(restored.isEnabled());
        assertEquals(1, restored.getScale());
    }

    @Test
    void validatesAndNotifiesOncePerRealChange() {
        var config = open();
        var count = config.integer("count", "Count", 3, 1, 10);
        var events = new ArrayList<Integer>();
        count.onChange(events::add);
        assertThrows(IllegalArgumentException.class, () -> config.toggle("count", "Collision", true));
        config.finish();
        var context = new AdapterContext();
        config.collect(context);
        var entry = context.settings().getFirst();
        assertFalse(entry.setAndSave("5"));
        assertFalse(count.set(11));
        assertTrue(entry.setNumeric(5));
        assertTrue(count.set(5));
        assertEquals(5, open().integer("count", "Count", 3, 1, 10).get());
        assertTrue(entry.reset());
        assertEquals(3, count.get());
        assertEquals(List.of(5, 3), events);
    }

    @Test
    void preservesUnknownKeysAndRejectsIncorrectTypesAndRanges() throws Exception {
        Path file = directory.resolve("sample.json");
        Files.writeString(file, """
            {"unknown":42,"flag":"false","count":999,"name":"invalid"}
            """);
        var config = open();
        assertTrue(config.toggle("flag", "Flag", true).get());
        assertEquals(2, config.integer("count", "Count", 2, 0, 10).get());
        assertEquals("OK", config.text("name", "Name", "OK", s -> s.length() <= 3).get());
        config.finish();
        assertEquals(42, open().integer("unknown", "Unknown", 0, 0, 100).get());
    }

    @Test
    void leavesUnchangedFilesAloneAndRollsBackAFailedWrite() throws Exception {
        Path file = directory.resolve("sample.json");
        String original = "{ \"flag\": false }";
        Files.writeString(file, original);
        var config = open();
        var flag = config.toggle("flag", "Flag", true);
        config.finish();
        assertEquals(original, Files.readString(file));
        Files.delete(file);
        Files.createDirectory(file);
        assertFalse(flag.set(true));
        assertFalse(flag.get());
    }

    @Test
    void backsUpMalformedInputBeforeRecovery() throws Exception {
        Files.writeString(directory.resolve("sample.json"), "{broken");
        var config = open();
        config.toggle("flag", "Flag", true);
        config.finish();
        try (var files = Files.list(directory)) {
            var backup = files.filter(p -> p.toString().endsWith(".invalid.json")).findFirst().orElseThrow();
            assertEquals("{broken", Files.readString(backup));
        }
        assertTrue(open().toggle("flag", "Flag", false).get());
        assertThrows(IllegalArgumentException.class, () -> new NativeConfig(directory, "../other", "Other"));
    }

    @Test
    void invalidWidgetsDoNotRegisterPartialSettings() throws Exception {
        var config = open();
        config.toggle("existing.scale", "Existing", true);
        for (String key : new String[]{null, "", "existing"}) {
            assertThrows(IllegalArgumentException.class, () -> config.hud(key, "Name", 1, 2, 1, () -> 40, () -> 20));
        }
        assertThrows(IllegalArgumentException.class, () -> config.hud("test", null, 1, 2, 1, () -> 40, () -> 20));
        assertThrows(IllegalArgumentException.class, () -> config.hud("test", "Name", 1, 40000, 1, () -> 40, () -> 20));
        assertThrows(IllegalArgumentException.class, () -> config.hud("test", "Name", 1, 2, Double.NaN, () -> 40, () -> 20));
        assertThrows(IllegalArgumentException.class, () -> config.toggle("other", " ", true));
        config.finish();
        var context = new AdapterContext();
        config.collect(context);
        assertEquals(1, context.settings().size());
        assertTrue(context.hudWidgets().isEmpty());
        var stored = JsonParser.parseString(Files.readString(directory.resolve("sample.json")));
        assertEquals(java.util.Set.of("existing.scale"), stored.getAsJsonObject().keySet());
    }

    @Test
    void rejectsFractionalAndOverflowingIntegersWithoutTruncation() throws Exception {
        Files.writeString(directory.resolve("sample.json"), """
            {"fraction":3.7,"overflow":4294967301,"exact":3.0}
            """);
        var config = open();
        assertEquals(9, config.integer("fraction", "Fraction", 9, 0, 100).get());
        assertEquals(9, config.integer("overflow", "Overflow", 9, 0, 100).get());
        assertEquals(3, config.integer("exact", "Exact", 9, 0, 100).get());
    }

    @Test
    void preservesInvalidUtf8ExactlyAndRecoversOnlyOnce() throws Exception {
        byte[] raw = {'{', (byte) 0xc3};
        Path file = directory.resolve("sample.json");
        Files.write(file, raw);
        open().finish();
        open().finish();
        assertEquals("{}", Files.readString(file));
        try (var files = Files.list(directory)) {
            var backups = files.filter(p -> p.toString().endsWith(".invalid.json")).toList();
            assertEquals(1, backups.size());
            assertArrayEquals(raw, Files.readAllBytes(backups.getFirst()));
        }
    }

    @Test
    void supportsCategoriesSubcategoriesAndMetadata() {
        var config = open();
        var topLevel = config.toggle("top", "Top Toggle", true);

        var sync = config.category("SkyHigh Sync");
        var syncEnabled = sync.toggle("sync.enabled", "Enable Sync", false)
            .description("Sync SkyBlock data to SkyHigh")
            .searchTags("cloud", "skyhigh");

        config.category("SkyHigh Sync", cat ->
            cat.subcategory("Connection", sub -> {
                sub.text("sync.url", "Endpoint URL", "https://example.invalid")
                    .description("Base API endpoint")
                    .searchTags(List.of("http", "endpoint"));
                sub.subcategory("Advanced", adv ->
                    adv.integer("sync.interval", "Sync Interval", 30, 5, 300, 5)
                        .description("Seconds between syncs"));
            })
        );

        assertThrows(IllegalArgumentException.class, () -> config.category(" "));
        assertThrows(IllegalArgumentException.class, () -> sync.subcategory(""));
        config.finish();

        assertThrows(IllegalStateException.class, () -> syncEnabled.description("Too late"));
        assertThrows(IllegalStateException.class, () -> syncEnabled.searchTags("late"));

        var context = new AdapterContext();
        config.collect(context);

        var topEntry = find(context, "sample:top");
        assertEquals("General", topEntry.category());
        assertEquals("", topEntry.subcategory());

        var enabledEntry = find(context, "sample:sync.enabled");
        assertEquals("SkyHigh Sync", enabledEntry.category());
        assertEquals("", enabledEntry.subcategory());
        assertEquals("Sync SkyBlock data to SkyHigh", enabledEntry.description());
        assertEquals(List.of("cloud", "skyhigh"), enabledEntry.searchTags());

        var urlEntry = find(context, "sample:sync.url");
        assertEquals("SkyHigh Sync", urlEntry.category());
        assertEquals("Connection", urlEntry.subcategory());
        assertEquals("Base API endpoint", urlEntry.description());
        assertEquals(List.of("http", "endpoint"), urlEntry.searchTags());

        var intervalEntry = find(context, "sample:sync.interval");
        assertEquals("SkyHigh Sync", intervalEntry.category());
        assertEquals("Connection \u203A Advanced", intervalEntry.subcategory());
        assertEquals(5.0, intervalEntry.step());
        assertEquals(true, topLevel.get());
    }

    @Test
    void supportsDoubleAndFloatWithStepValidationAndPersistence() throws Exception {
        var config = open();
        var zoom = config.decimal("aim.zoom", "Zoom Multiplier", 1.5, 1.0, 4.0, 0.01);
        var fov = config.floating("aim.fov", "FOV Factor", 0.5f, 0.1f, 2.0f, 0.05f);
        assertThrows(IllegalArgumentException.class, () -> config.decimal("bad.range", "Bad", 1.0, 5.0, 1.0, 0.1));
        assertThrows(IllegalArgumentException.class, () -> config.decimal("bad.step", "Bad", 1.0, 0.0, 2.0, 0.0));
        assertThrows(IllegalArgumentException.class, () -> config.floating("bad.nan", "Bad", Float.NaN, 0f, 1f, 0.1f));
        config.finish();

        var context = new AdapterContext();
        config.collect(context);
        var zoomEntry = find(context, "sample:aim.zoom");
        var fovEntry = find(context, "sample:aim.fov");

        assertEquals(SettingType.DOUBLE, zoomEntry.type());
        assertEquals(1.0, zoomEntry.min());
        assertEquals(4.0, zoomEntry.max());
        assertEquals(0.01, zoomEntry.step());

        assertEquals(SettingType.FLOAT, fovEntry.type());
        assertEquals(0.1, fovEntry.min(), 1e-6);
        assertEquals(2.0, fovEntry.max(), 1e-6);
        assertEquals(0.05, fovEntry.step(), 1e-6);

        assertFalse(zoom.set(Double.NaN));
        assertFalse(zoom.set(Double.POSITIVE_INFINITY));
        assertFalse(zoom.set(4.5));
        assertFalse(fov.set(Float.NaN));
        assertFalse(fov.set(0.05f));

        assertTrue(zoomEntry.setNumeric(2.25));
        assertTrue(fovEntry.setNumeric(1.25));
        assertEquals(2.25, zoom.get(), 1e-6);
        assertEquals(1.25f, fov.get(), 1e-6);

        var reloaded = open();
        assertEquals(2.25, reloaded.decimal("aim.zoom", "Zoom Multiplier", 1.5, 1.0, 4.0, 0.01).get(), 1e-6);
        assertEquals(1.25f, reloaded.floating("aim.fov", "FOV Factor", 0.5f, 0.1f, 2.0f, 0.05f).get(), 1e-6);

        // Invalid JSON values fall back to defaults
        Files.writeString(directory.resolve("sample.json"), """
            {"aim.zoom":"nope","aim.fov":1e300}
            """);
        var fallback = open();
        assertEquals(1.5, fallback.decimal("aim.zoom", "Zoom Multiplier", 1.5, 1.0, 4.0, 0.01).get(), 1e-6);
        assertEquals(0.5f, fallback.floating("aim.fov", "FOV Factor", 0.5f, 0.1f, 2.0f, 0.05f).get(), 1e-6);
    }

    @Test
    void supportsEnumsWithLabelsSafeSerializationAndFallback() throws Exception {
        var config = open();
        var mode = config.enumeration("render.mode", "Render Mode", RenderMode.FAST);
        var customLabeled = config.enumeration("render.alt", "Alt Mode", RenderMode.CUSTOM,
            m -> "Mode: " + m.name());
        config.finish();

        var context = new AdapterContext();
        config.collect(context);
        var modeEntry = find(context, "sample:render.mode");
        var altEntry = find(context, "sample:render.alt");

        assertEquals(SettingType.ENUM, modeEntry.type());
        assertEquals(List.of("Fast", "Fancy Glow", "Custom"), modeEntry.enumLabels());
        assertEquals(List.of(RenderMode.FAST, RenderMode.FANCY_GLOW, RenderMode.CUSTOM), modeEntry.enumValues());
        assertEquals(List.of("Mode: FAST", "Mode: FANCY_GLOW", "Mode: CUSTOM"), altEntry.enumLabels());

        assertTrue(modeEntry.cycleEnum(1));
        assertEquals(RenderMode.FANCY_GLOW, mode.get());
        assertEquals("Fancy Glow", modeEntry.formattedValue());

        // Enum constant with anonymous class body works through SettingAccess
        assertTrue(modeEntry.cycleEnum(1));
        assertEquals(RenderMode.CUSTOM, mode.get());
        assertTrue(altEntry.cycleEnum(1));
        assertEquals(RenderMode.FAST, customLabeled.get());

        // Persisted by enum name
        var json = JsonParser.parseString(Files.readString(directory.resolve("sample.json"))).getAsJsonObject();
        assertEquals("CUSTOM", json.get("render.mode").getAsString());
        assertEquals("FAST", json.get("render.alt").getAsString());

        var reloaded = open();
        assertEquals(RenderMode.CUSTOM, reloaded.enumeration("render.mode", "Render Mode", RenderMode.FAST).get());

        // Unknown enum name falls back to default
        Files.writeString(directory.resolve("sample.json"), """
            {"render.mode":"REMOVED_CONSTANT"}
            """);
        assertEquals(RenderMode.FAST, open().enumeration("render.mode", "Render Mode", RenderMode.FAST).get());
    }

    @Test
    void supportsColorsWithHexSerializationAndFallback() throws Exception {
        var config = open();
        var accent = config.color("ui.accent", "Accent Color", 0xFF336699);
        var overlay = config.color("ui.overlay", "Overlay Tint", 0x80112233);
        config.finish();

        var context = new AdapterContext();
        config.collect(context);
        var accentEntry = find(context, "sample:ui.accent");
        assertEquals(SettingType.COLOR, accentEntry.type());
        assertEquals(0xFF336699, accentEntry.getColorValue());
        assertEquals("#336699", accentEntry.formattedValue());

        var json = JsonParser.parseString(Files.readString(directory.resolve("sample.json"))).getAsJsonObject();
        assertEquals("#336699", json.get("ui.accent").getAsString());
        assertEquals("#80112233", json.get("ui.overlay").getAsString());

        assertTrue(accentEntry.setAndSave("#ABCDEF"));
        assertEquals(0xFFABCDEF, accent.get());
        assertTrue(overlay.set(0x40AABBCC));

        var reloaded = open();
        assertEquals(0xFFABCDEF, reloaded.color("ui.accent", "Accent Color", 0xFF000000).get());
        assertEquals(0x40AABBCC, reloaded.color("ui.overlay", "Overlay Tint", 0xFF000000).get());

        // Invalid color strings fall back to default
        Files.writeString(directory.resolve("sample.json"), """
            {"ui.accent":"not-a-color","ui.overlay":12345}
            """);
        var fallback = open();
        assertEquals(0xFF336699, fallback.color("ui.accent", "Accent Color", 0xFF336699).get());
        assertEquals(0x80112233, fallback.color("ui.overlay", "Overlay Tint", 0x80112233).get());
    }

    @Test
    void supportsNonPersistedActions() throws Exception {
        var runs = new AtomicInteger();
        var config = open();
        var action = config.category("Sync")
            .action("sync.now", "Sync Now", runs::incrementAndGet)
            .description("Trigger an immediate sync")
            .searchTags("push", "refresh");
        config.finish();

        var context = new AdapterContext();
        config.collect(context);
        var entry = find(context, "sample:sync.now");

        assertEquals(SettingType.ACTION, entry.type());
        assertEquals("Sync", entry.category());
        assertEquals("Trigger an immediate sync", entry.description());
        assertEquals(List.of("push", "refresh"), entry.searchTags());
        assertEquals("Run", entry.formattedValue());
        assertFalse(entry.isModified());
        assertFalse(entry.setAndSave(Boolean.FALSE));

        assertTrue(entry.triggerAction());
        action.trigger();
        assertEquals(2, runs.get());

        // Actions never write a dummy key to disk
        assertFalse(Files.exists(directory.resolve("sample.json")));
    }

    @Test
    void supportsSimpleTextSecretMaskingAndSeedingErgonomics() throws Exception {
        var config = open();
        var url = config.text("sync.url", "URL", "");
        var token = config.secret("sync.token", "API Token", "");
        var interval = config.integer("sync.interval", "Interval", 60, 10, 300);
        config.finish();

        var context = new AdapterContext();
        config.collect(context);
        var tokenEntry = find(context, "sample:sync.token");

        assertTrue(tokenEntry.isSecret());
        assertEquals("", tokenEntry.formattedValue());

        // Batch update seeds defaults in one write
        assertTrue(config.batch(() -> {
            assertTrue(url.setIfBlank("https://skyhigh.example"));
            assertTrue(token.setIfBlank("super-secret-token-value"));
            assertTrue(interval.setIfDefault(30));
        }));

        // Subsequent setIfBlank / setIfDefault do not overwrite user values
        assertFalse(url.setIfBlank("https://other.example"));
        assertFalse(interval.setIfDefault(90));
        assertFalse(interval.setIfBlank(120));

        assertEquals("https://skyhigh.example", url.get());
        assertEquals("super-secret-token-value", token.get());
        assertEquals("super-secret-token-value", tokenEntry.getStringValue());
        assertEquals("\u2022".repeat(12), tokenEntry.formattedValue());
        assertEquals(30, interval.get());

        var reloaded = open();
        assertEquals("https://skyhigh.example", reloaded.text("sync.url", "URL", "").get());
        assertEquals("super-secret-token-value", reloaded.secret("sync.token", "API Token", "").get());
        assertEquals(30, reloaded.integer("sync.interval", "Interval", 60, 10, 300).get());
    }
}
