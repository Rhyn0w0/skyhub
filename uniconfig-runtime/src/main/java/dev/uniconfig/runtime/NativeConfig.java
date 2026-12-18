package dev.uniconfig.runtime;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/** A native schema and its backing file. Adapted settings never enter this store. */
public final class NativeConfig {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private final String modId;
    private final String modName;
    private final Path file;
    private final JsonObject document;
    private final Map<String, SettingEntry> settings = new LinkedHashMap<>();
    private final List<HudWidget> widgets = new ArrayList<>();
    private boolean finished;
    private boolean needsInitialization;

    NativeConfig(Path directory, String modId, String modName) {
        if (!modId.matches("[a-z][a-z0-9_-]{1,63}")) throw new IllegalArgumentException(modId);
        this.modId = modId;
        this.modName = modName;
        file = directory.resolve(modId + ".json");
        document = read();
    }

    private JsonObject read() {
        try {
            if (Files.notExists(file)) return new JsonObject();
            try {
                return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            } catch (CharacterCodingException | RuntimeException malformed) {
                Path backup = Files.createTempFile(file.getParent(), modId + "-", ".invalid.json");
                Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
                needsInitialization = true;
                LoggerFactory.getLogger(NativeConfig.class).warn("Saved invalid config to {}", backup, malformed);
                return new JsonObject();
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), modId + "-", ".tmp");
            try {
                Files.writeString(temp, JSON.toJson(document));
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException failure) {
            LoggerFactory.getLogger(NativeConfig.class).error("Cannot save {}", file, failure);
            throw new UncheckedIOException(failure);
        }
    }

    void finish() {
        if (needsInitialization) save();
        finished = true;
    }

    void collect(AdapterContext context) {
        settings.values().forEach(context::addSetting);
        widgets.forEach(context::addHudWidget);
        context.markHealthy(modId, "UniConfig", "Native configuration");
    }

    public final class Value<T> {
        private final String key;
        private final T initial;
        private final Predicate<T> valid;
        private final List<Consumer<T>> listeners = new ArrayList<>();
        private T value;

        private Value(String key, T initial, Predicate<T> valid) {
            this.key = key;
            this.initial = Objects.requireNonNull(initial);
            this.valid = valid;
            if (!valid.test(initial)) throw new IllegalArgumentException("Invalid default for " + key);
            value = initial;
            var stored = document.get(key);
            if (stored != null && stored.isJsonPrimitive()) {
                var primitive = stored.getAsJsonPrimitive();
                if (initial instanceof Number ? primitive.isNumber()
                    : initial instanceof Boolean ? primitive.isBoolean() : primitive.isString()) {
                    try {
                        @SuppressWarnings("unchecked")
                        T loaded = initial instanceof Integer
                            ? (T) Integer.valueOf(primitive.getAsBigDecimal().intValueExact())
                            : (T) JSON.fromJson(stored, initial.getClass());
                        if (loaded != null && valid.test(loaded)) value = loaded;
                    } catch (RuntimeException invalid) {
                        LoggerFactory.getLogger(NativeConfig.class).warn("Invalid value for {} in {}", key, file);
                    }
                }
            }
            var encoded = JSON.toJsonTree(value);
            if (!encoded.equals(stored)) {
                needsInitialization = true;
                document.add(key, encoded);
            }
        }

        public T get() { return value; }
        public void onChange(Consumer<T> listener) { listeners.add(Objects.requireNonNull(listener)); }
        public boolean set(T next) { return update(next, true); }
        public void reset() { set(initial); }

        private boolean update(T next, boolean persist) {
            if (next == null || !valid.test(next)) return false;
            if (Objects.equals(value, next)) return true;
            var previous = document.get(key);
            document.add(key, JSON.toJsonTree(next));
            try {
                if (!finished) needsInitialization = true;
                else if (persist) save();
            } catch (UncheckedIOException failure) {
                document.add(key, previous);
                return false;
            }
            value = next;
            for (var listener : List.copyOf(listeners)) {
                try {
                    listener.accept(next);
                } catch (RuntimeException failure) {
                    LoggerFactory.getLogger(NativeConfig.class).warn("Listener failed for {}:{}", modId, key, failure);
                }
            }
            return true;
        }
    }

    private void validateSetting(String key, String name) {
        if (finished) throw new IllegalStateException("Registration is closed");
        if (key == null || !key.matches("[a-zA-Z0-9_.-]+") || settings.containsKey(key)) {
            throw new IllegalArgumentException("Invalid or duplicate key: " + key);
        }
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Missing name for " + key);
    }

    private <T> Value<T> add(String key, String name, String category, SettingType type, T initial,
                             Predicate<T> valid, Consumer<SettingEntry.Builder> options) {
        validateSetting(key, name);
        var value = new Value<>(key, initial, valid);
        var builder = SettingEntry.builder().modId(modId).modName(modName).id(modId + ":" + key)
            .name(name).category(category).type(type).access(new SettingAccess() {
                public Object get() { return value.get(); }
                public Object defaultValue() { return initial; }
                @SuppressWarnings("unchecked")
                public boolean set(Object next) {
                    return initial.getClass().isInstance(next) && value.set((T) next);
                }
            });
        options.accept(builder);
        settings.put(key, builder.build());
        return value;
    }

    public Value<Boolean> toggle(String key, String name, boolean initial) {
        return add(key, name, "General", SettingType.BOOLEAN, initial, v -> true, b -> {});
    }

    public Value<Integer> integer(String key, String name, int initial, int min, int max) {
        return add(key, name, "General", SettingType.INT, initial, v -> v >= min && v <= max,
            b -> b.range(min, max, 1));
    }

    public Value<String> text(String key, String name, String initial, Predicate<String> validator) {
        return add(key, name, "General", SettingType.STRING, initial, validator, b -> {});
    }

    public HudWidget hud(String key, String name, int x, int y, double scale, IntSupplier width, IntSupplier height) {
        validateSetting(key, name);
        for (String suffix : List.of(".enabled", ".x", ".y", ".scale")) {
            validateSetting(key + suffix, name);
        }
        Objects.requireNonNull(width);
        Objects.requireNonNull(height);
        if (!validCoordinate(x) || !validCoordinate(y) || !validScale(scale)) {
            throw new IllegalArgumentException("Invalid HUD defaults for " + key);
        }
        String category = "HUD / " + name;
        var enabled = add(key + ".enabled", name + " enabled", category, SettingType.BOOLEAN, true, v -> true, b -> {});
        var left = coordinate(key + ".x", name + " X", category, x);
        var top = coordinate(key + ".y", name + " Y", category, y);
        var zoom = add(key + ".scale", name + " scale", category, SettingType.DOUBLE, scale,
            NativeConfig::validScale, b -> b.range(0.25, 4, 0.01));
        var widget = HudWidget.builder().id(modId + ":" + key).modId(modId).modName(modName).name(name)
            .enabled(enabled::get, v -> enabled.update(v, false))
            .position(left::get, top::get, v -> left.update(v, false), v -> top.update(v, false))
            .scale(zoom::get, v -> zoom.update(v, false)).size(width, height)
            .resetHook(() -> {
                enabled.update(true, false);
                left.update(x, false);
                top.update(y, false);
                zoom.update(scale, false);
            }).saveHook(this::save).build();
        widgets.add(widget);
        return widget;
    }

    private static boolean validCoordinate(int value) { return value >= -32768 && value <= 32767; }
    private static boolean validScale(double value) { return value >= 0.25 && value <= 4; }

    private Value<Integer> coordinate(String key, String name, String category, int initial) {
        return add(key, name, category, SettingType.INT, initial, NativeConfig::validCoordinate,
            b -> b.range(-32768, 32767, 1));
    }
}
