# SkyHub adapters

SkyHub includes fourteen Fabric adapter mods inside its release JAR. Each one has a stable Fabric ID and a separate version. The Mod Menu fallback uses the same entrypoint inside SkyHub because it needs SkyHub's native command catalogue. MoulConfig and Dandelion are helpers packaged with their respective callers, SkyHanni and Skyblocker.

## Build and install

Use JDK 25 from the repository root.

```sh
./gradlew :adapters:skyhanni:build
./gradlew :adapters:example:build
```

Run `./gradlew test` at the repository root for the shared adapter and packaging tests. Each build puts the standalone JAR in that adapter's `build/libs/` directory. Install it alongside a SkyHub build with adapter discovery and restart Minecraft. Keep the dependency on the Fabric alias `skyhub_adapter_api_v1` so older SkyHub builds reject incompatible adapters. For a first-party update keep the existing mod ID and raise the adapter version. Remove any previous standalone copy before installing the update. Fabric resolves the standalone and nested copies by mod ID. Remove the standalone JAR to return to the bundled version.

For a local version override use `./gradlew :adapters:skyhanni:jar -PadapterVersion.skyhanni=1.0.1`. For a lasting version change set `adapterVersion.skyhanni=1.0.1` in the root Gradle properties. Rebuild SkyHub to include the new version in future downloads.

The example is excluded from SkyHub and its normal development launch. Install the example JAR, enable **SkyHub Adapter - Example** in SkyHub Mods, then search for **Example session toggle**. The toggle resets on restart.

## Write an external adapter

Use the [example source](example/src/main/java/example/ExampleAdapter.java) and its [Fabric descriptor](example/src/main/resources/fabric.mod.json) as a starting point. In a separate Fabric project, add a compatible SkyHub release JAR to the compile classpath with `compileOnly files('libs/skyhub.jar')`. Install SkyHub in the test instance too. Supply your own mod ID, package, license and version. Expand the descriptor placeholders in your build or replace them with literal versions.

- Register a public, no-argument implementation of `dev.uniconfig.runtime.ModAdapter` under `uniconfig:adapter`. Keep optional target classes out of the constructor and check `context.isModLoaded(...)` before accessing them.
- Collect the current entries on every refresh. Use stable, target-mod-prefixed IDs. Delegate reads, writes and saves to the owning mod. Never store a second copy of its settings.
- Lower priorities run first. Use 10–49 for individual mods, 50–89 for frameworks and 90–100 for fallbacks. Equal priorities sort by fully qualified class name. Repeating a class registers it once. The first entry for each setting or HUD ID wins.
- Only trusted JARs belong in the mods directory. Discovery runs adapter code in the Minecraft process. A failed adapter can leave partial entries from that refresh.

The API is internal and can change across SkyHub releases. Test independently distributed adapters against each supported host version.
