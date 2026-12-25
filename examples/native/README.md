# Native UniConfig example

Build with JDK 25 using `./gradlew :jar :examples:native:jar`. Install the SkyHub release JAR and the example JAR from this module's `build/libs` with Fabric API on Minecraft 26.3. The example is excluded from SkyHub's download. Enable **UniConfig Example** in SkyHub Mods and search for **Example counter**.

[NativeExample.java](src/main/java/example/NativeExample.java) registers a counter from a Fabric client initializer. The mod draws its own HUD. SkyHub edits the same position, scale, and visibility used by the renderer.

## Register settings

Call `UniConfig.register` once for your Fabric mod ID during client initialization. Use stable keys, which become JSON properties in `config/uniconfig/<mod-id>.json`. The registration function can return a record containing all the handles your mod needs.

```java
enum SyncMode { MANUAL, AUTOMATIC }

record Options(
    NativeConfig.Value<Boolean> enabled,
    NativeConfig.Value<String> endpoint,
    NativeConfig.Value<String> token,
    NativeConfig.Value<Double> multiplier,
    NativeConfig.Value<SyncMode> mode,
    NativeConfig.Value<Integer> accent
) {}

Options options = UniConfig.register("my_mod", config -> {
    var sync = config.category("Sync");
    var connection = sync.subcategory("Connection");

    var enabled = sync.toggle("sync.enabled", "Enable Sync", true)
        .description("Automatically push updates to your companion backend")
        .searchTags("cloud", "backend");
    var endpoint = connection.text("sync.endpoint", "Endpoint URL", "");
    var token = connection.secret("sync.token", "API Token", "")
        .description("Masked in SkyHub previews");
    var multiplier = config.decimal("aim.multiplier", "Zoom Multiplier", 1.5, 1.0, 4.0, 0.01);
    var mode = sync.enumeration("sync.mode", "Sync Mode", SyncMode.AUTOMATIC);
    var accent = config.color("ui.accent", "Accent Color", 0xFF336699);

    sync.action("sync.now", "Sync Now", () -> runSync())
        .description("Trigger an immediate sync");

    return new Options(enabled, endpoint, token, multiplier, mode, accent);
});

options.multiplier().onChange(value -> updateZoom(value));
```

### Supported setting types

- `toggle(key, name, initial)` — `SettingType.BOOLEAN`
- `integer(key, name, initial, min, max[, step])` — `SettingType.INT`
- `decimal(key, name, initial, min, max[, step])` — `SettingType.DOUBLE`
- `floating(key, name, initial, min, max[, step])` — `SettingType.FLOAT`
- `text(key, name, initial[, validator])` — `SettingType.STRING`
- `secret(key, name, initial[, validator])` — `SettingType.STRING` with masked UI preview
- `enumeration(key, name, initial[, labeler])` — `SettingType.ENUM` (persisted by enum name)
- `color(key, name, initialArgb)` — `SettingType.COLOR` (persisted as `#RRGGBB` / `#AARRGGBB`)
- `action(key, name, callback)` — `SettingType.ACTION` (button in SkyHub UI; never persisted)
- `hud(key, name, x, y, scale, width, height)` — `HudWidget` with live position/scale/visibility

### Runtime ergonomics

- Use `category(name)` / `category(name, cat -> ...)` and `subcategory(name)` / `subcategory(name, sub -> ...)` to organize settings.
- Chain `.description(...)` and `.searchTags(...)` during registration before `UniConfig.register` returns.
- Use `get()`, `set(value)`, `setIfDefault(value)`, `setIfBlank(value)`, and `reset()` on the client thread.
- Wrap one-time migrations or default seeding in `config.batch(() -> { ... })` to perform a single atomic write.
- A rejected value or failed write returns `false` from `set`. Listeners run after a successful change.
- HUD handles use the existing editor's explicit save step so dragging avoids per-frame writes. Call `widget.save()` after programmatic layout edits.

## Consuming `uniconfig-runtime` from another mod

Declare `skyhub_native_config_v1` in your `fabric.mod.json` `depends` block (see [fabric.mod.json](src/main/resources/fabric.mod.json)) so Fabric ensures SkyHub is present at runtime, and add `dev.skyhub:uniconfig-runtime` as `compileOnly` in Gradle.

### Option 1: Local Maven (`publishToMavenLocal`)

In your SkyHub checkout:

```bash
./gradlew :uniconfig-api:publishToMavenLocal :uniconfig-runtime:publishToMavenLocal
```

In your mod's `build.gradle`:

```groovy
repositories {
    mavenLocal()
}

dependencies {
    compileOnly "dev.skyhub:uniconfig-runtime:0.1.1-beta.1+mc26.3"
}
```

### Option 2: Gradle composite build (`includeBuild`)

In your mod's `settings.gradle`:

```groovy
includeBuild('../skyhub') {
    dependencySubstitution {
        substitute module('dev.skyhub:uniconfig-api') using project(':uniconfig-api')
        substitute module('dev.skyhub:uniconfig-runtime') using project(':uniconfig-runtime')
    }
}
```

Then depend on `compileOnly "dev.skyhub:uniconfig-runtime"` in `build.gradle`.

### Option 3: JitPack

```groovy
repositories {
    maven { url = 'https://jitpack.io' }
}

dependencies {
    compileOnly 'com.github.Rhyn0w0.skyhub:uniconfig-runtime:<tag-or-commit>'
}
```

Existing mods with their own persistence can use [adapters](../../adapters/README.md) instead.
