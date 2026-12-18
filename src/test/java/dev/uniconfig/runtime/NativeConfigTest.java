package dev.uniconfig.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class NativeConfigTest {
    @TempDir Path directory;

    private NativeConfig open() {
        return new NativeConfig(directory, "sample", "Sample");
    }

    @Test
    void bothEditorsShareLiveValuesAndPersistAcrossRestarts() {
        var config = open();
        var widget = config.hud("timer", "Timer", 12, 18, 1, () -> 80, () -> 20);
        config.finish();
        var context = new AdapterContext();
        config.collect(context);
        var x = context.settings().stream().filter(entry -> entry.id().equals("sample:timer.x")).findFirst().orElseThrow();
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
        assertEquals(java.util.List.of(5, 3), events);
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
}
