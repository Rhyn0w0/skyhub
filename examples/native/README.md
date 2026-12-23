# Native UniConfig example

Build with JDK 25 using `./gradlew :jar :examples:native:jar`. Install the SkyHub release JAR and the example JAR from this module's `build/libs` with Fabric API on Minecraft 26.2. The example is excluded from SkyHub's download. Enable **UniConfig Example** in SkyHub Mods and search for **Example counter**.

[NativeExample.java](src/main/java/example/NativeExample.java) registers a counter from a Fabric client initializer. The mod draws its own HUD. SkyHub edits the same position, scale and visibility used by the renderer.

## Register settings

Call `UniConfig.register` once for your Fabric mod ID during client initialization. Use stable keys, which become JSON properties in `config/uniconfig/<mod-id>.json`. The registration function can return a record containing all the handles your mod needs.

```java
record Options(NativeConfig.Value<Boolean> enabled, NativeConfig.Value<Integer> limit) {}

Options options = UniConfig.register("my_mod", config -> new Options(
    config.toggle("enabled", "Enabled", true),
    config.integer("limit", "Limit", 5, 1, 100)
));

options.limit().onChange(limit -> refreshDisplay(limit));
```

Use `get()`, `set(value)` and `reset()` on the client thread. A rejected value or failed write returns false from `set`. Listeners run after a successful change. Text fields take a validation predicate. HUD handles use the existing editor's explicit save step so dragging avoids per-frame writes. Call `widget.save()` after programmatic layout edits.

The native API is experimental and currently ships inside SkyHub. Depend on the Fabric alias `skyhub_native_config_v1` as shown in the [example descriptor](src/main/resources/fabric.mod.json). Existing mods with their own persistence can use [adapters](../../adapters/README.md) instead.
