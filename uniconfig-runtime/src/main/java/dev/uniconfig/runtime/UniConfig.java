package dev.uniconfig.runtime;

import net.fabricmc.loader.api.FabricLoader;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** Register once per mod during client initialization. Values and widgets are live on the client thread. */
public final class UniConfig {
    private static final Map<String, NativeConfig> CONFIGS = new LinkedHashMap<>();

    private UniConfig() {}

    public static <T> T register(String modId, Function<NativeConfig, T> define) {
        Objects.requireNonNull(define, "define");
        var loader = FabricLoader.getInstance();
        var mod = loader.getModContainer(modId).orElseThrow(() -> new IllegalArgumentException("Unknown mod " + modId));
        if (CONFIGS.containsKey(modId)) throw new IllegalStateException("Already registered " + modId);
        var config = new NativeConfig(loader.getConfigDir().resolve("uniconfig"), modId, mod.getMetadata().getName());
        T result = Objects.requireNonNull(define.apply(config));
        config.finish();
        CONFIGS.put(modId, config);
        return result;
    }

    static int registrationCount() { return CONFIGS.size(); }

    static void collect(AdapterContext context) {
        CONFIGS.values().forEach(config -> config.collect(context));
    }
}
