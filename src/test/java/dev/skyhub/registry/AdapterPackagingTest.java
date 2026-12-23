package dev.skyhub.registry;

import com.google.gson.JsonParser;
import dev.uniconfig.runtime.ModAdapter;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.*;

class AdapterPackagingTest {
    @Test
    void releaseContainsLoadableAdaptersWithoutBundlingTheExampleOrDuplicatingTheRuntime() throws Exception {
        var ids = new HashSet<String>();
        String jarPath = System.getProperty("skyhub.testJar");
        assertNotNull(jarPath, "Run this packaging test with ./gradlew test");
        try (var host = new ZipFile(jarPath)) {
            var descriptor = host.getInputStream(host.getEntry("fabric.mod.json")).readAllBytes();
            var metadata = JsonParser.parseString(new String(descriptor, StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("skyhub_adapter_api_v1", metadata.getAsJsonArray("provides").get(0).getAsString());
            assertTrue(metadata.getAsJsonArray("provides").contains(new com.google.gson.JsonPrimitive("skyhub_native_config_v1")));
            for (var jar : metadata.getAsJsonArray("jars")) {
                String file = jar.getAsJsonObject().get("file").getAsString();
                if (!file.startsWith("META-INF/jars/skyhub-adapter-")) continue;
                try (var nested = new ZipInputStream(host.getInputStream(host.getEntry(file)))) {
                    var files = new HashSet<String>();
                    String json = null;
                    for (var entry = nested.getNextEntry(); entry != null; entry = nested.getNextEntry()) {
                        files.add(entry.getName());
                        assertFalse(entry.getName().startsWith("dev/uniconfig/"));
                        if (entry.getName().equals("fabric.mod.json")) {
                            json = new String(nested.readAllBytes(), StandardCharsets.UTF_8);
                        }
                    }
                    assertNotNull(json, file);
                    var mod = JsonParser.parseString(json).getAsJsonObject();
                    assertTrue(ids.add(mod.get("id").getAsString()), file);
                    assertTrue(mod.getAsJsonObject("depends").has("skyhub_adapter_api_v1"));
                    var menu = mod.getAsJsonObject("custom").getAsJsonObject("modmenu");
                    assertEquals("skyhub", menu.get("parent").getAsString());
                    assertEquals("library", menu.getAsJsonArray("badges").get(0).getAsString());
                    var entrypoints = mod.getAsJsonObject("entrypoints").getAsJsonArray("uniconfig:adapter");
                    assertEquals(1, entrypoints.size());
                    String type = entrypoints.get(0).getAsString();
                    String path = type.replace('.', '/') + ".class";
                    assertTrue(files.contains(path), path);
                    assertNull(host.getEntry(path), path);
                    Class.forName(type).asSubclass(ModAdapter.class).getConstructor().newInstance();
                }
            }
        }
        assertEquals(Set.of(
            "skyhub_adapter_skyhanni", "skyhub_adapter_skyblocker", "skyhub_adapter_odin",
            "skyhub_adapter_sbo", "skyhub_adapter_stella", "skyhub_adapter_feesh",
            "skyhub_adapter_dungeonsguide", "skyhub_adapter_resourceful", "skyhub_adapter_meowdding",
            "skyhub_adapter_midnightlib", "skyhub_adapter_oneconfig", "skyhub_adapter_yacl",
            "skyhub_adapter_clothconfig", "skyhub_adapter_owolib"
        ), ids);
    }
}
