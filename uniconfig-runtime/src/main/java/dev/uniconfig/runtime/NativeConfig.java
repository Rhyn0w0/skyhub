package dev.uniconfig.runtime;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.CharacterCodingException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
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
    private final Section general = new Section("General", "");
    private boolean finished;
    private boolean needsInitialization;
    private int batchDepth;
    private boolean batchDirty;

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

    /**
     * Runs multiple programmatic setting updates and writes the config file once at the end.
     * Useful for one-time migrations or seeding baked defaults.
     */
    public boolean batch(Runnable updates) {
        Objects.requireNonNull(updates, "updates");
        batchDepth++;
        try {
            updates.run();
        } finally {
            batchDepth--;
        }
        if (batchDepth == 0 && batchDirty) {
            batchDirty = false;
            if (!finished) {
                needsInitialization = true;
                return true;
            }
            try {
                save();
                return true;
            } catch (UncheckedIOException failure) {
                return false;
            }
        }
        return true;
    }

    private interface Codec<T> {
        JsonElement encode(T value);
        T decode(JsonElement stored);
    }

    private static final Codec<Boolean> BOOLEAN_CODEC = new Codec<>() {
        @Override public JsonElement encode(Boolean value) { return new JsonPrimitive(value); }
        @Override public Boolean decode(JsonElement stored) {
            return stored.isJsonPrimitive() && stored.getAsJsonPrimitive().isBoolean()
                ? stored.getAsBoolean() : null;
        }
    };

    private static final Codec<Integer> INT_CODEC = new Codec<>() {
        @Override public JsonElement encode(Integer value) { return new JsonPrimitive(value); }
        @Override public Integer decode(JsonElement stored) {
            if (!stored.isJsonPrimitive() || !stored.getAsJsonPrimitive().isNumber()) return null;
            try {
                return stored.getAsBigDecimal().intValueExact();
            } catch (ArithmeticException | NumberFormatException ignored) {
                return null;
            }
        }
    };

    private static final Codec<Float> FLOAT_CODEC = new Codec<>() {
        @Override public JsonElement encode(Float value) {
            return new JsonPrimitive(new BigDecimal(Float.toString(value)));
        }
        @Override public Float decode(JsonElement stored) {
            if (!stored.isJsonPrimitive() || !stored.getAsJsonPrimitive().isNumber()) return null;
            try {
                double d = stored.getAsDouble();
                if (!Double.isFinite(d) || Math.abs(d) > Float.MAX_VALUE) return null;
                return (float) d;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
    };

    private static final Codec<Double> DOUBLE_CODEC = new Codec<>() {
        @Override public JsonElement encode(Double value) { return new JsonPrimitive(value); }
        @Override public Double decode(JsonElement stored) {
            if (!stored.isJsonPrimitive() || !stored.getAsJsonPrimitive().isNumber()) return null;
            try {
                double d = stored.getAsDouble();
                return Double.isFinite(d) ? d : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
    };

    private static final Codec<String> STRING_CODEC = new Codec<>() {
        @Override public JsonElement encode(String value) { return new JsonPrimitive(value); }
        @Override public String decode(JsonElement stored) {
            return stored.isJsonPrimitive() && stored.getAsJsonPrimitive().isString()
                ? stored.getAsString() : null;
        }
    };

    private static final Codec<Integer> COLOR_CODEC = new Codec<>() {
        @Override public JsonElement encode(Integer value) { return new JsonPrimitive(formatColor(value)); }
        @Override public Integer decode(JsonElement stored) {
            if (!stored.isJsonPrimitive() || !stored.getAsJsonPrimitive().isString()) return null;
            return parseHexColor(stored.getAsString());
        }
    };

    private static <E extends Enum<E>> Codec<E> enumCodec(Class<E> enumType) {
        return new Codec<>() {
            @Override public JsonElement encode(E value) { return new JsonPrimitive(value.name()); }
            @Override public E decode(JsonElement stored) {
                if (!stored.isJsonPrimitive() || !stored.getAsJsonPrimitive().isString()) return null;
                try {
                    return Enum.valueOf(enumType, stored.getAsString());
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            }
        };
    }

    private static String formatColor(int argb) {
        if ((argb >>> 24) == 0xFF) {
            return String.format(Locale.ROOT, "#%06X", argb & 0xFFFFFF);
        }
        return String.format(Locale.ROOT, "#%08X", argb);
    }

    private static Integer parseHexColor(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        String hex = trimmed.startsWith("#") ? trimmed.substring(1) : trimmed;
        if (hex.length() == 6 && hex.matches("[0-9a-fA-F]{6}")) {
            return 0xFF000000 | Integer.parseInt(hex, 16);
        }
        if (hex.length() == 8 && hex.matches("[0-9a-fA-F]{8}")) {
            return (int) Long.parseLong(hex, 16);
        }
        return null;
    }

    public final class Value<T> {
        private final String key;
        private final T initial;
        private final Predicate<T> valid;
        private final Codec<T> codec;
        private final SettingEntry.Builder entryBuilder;
        private final List<Consumer<T>> listeners = new ArrayList<>();
        private T value;

        private Value(String key, T initial, Predicate<T> valid, Codec<T> codec, SettingEntry.Builder entryBuilder) {
            this.key = key;
            this.initial = Objects.requireNonNull(initial);
            this.valid = valid;
            this.codec = codec;
            this.entryBuilder = entryBuilder;
            if (!valid.test(initial)) throw new IllegalArgumentException("Invalid default for " + key);
            value = initial;
            var stored = document.get(key);
            if (stored != null && !stored.isJsonNull()) {
                try {
                    T loaded = codec.decode(stored);
                    if (loaded != null && valid.test(loaded)) {
                        value = loaded;
                    } else if (loaded == null) {
                        LoggerFactory.getLogger(NativeConfig.class).warn("Invalid value for {} in {}", key, file);
                    }
                } catch (RuntimeException invalid) {
                    LoggerFactory.getLogger(NativeConfig.class).warn("Invalid value for {} in {}", key, file);
                }
            }
            var encoded = codec.encode(value);
            if (!encoded.equals(stored)) {
                needsInitialization = true;
                document.add(key, encoded);
            }
        }

        public T get() { return value; }
        public T defaultValue() { return initial; }
        public void onChange(Consumer<T> listener) { listeners.add(Objects.requireNonNull(listener)); }
        public boolean set(T next) { return update(next, true); }
        public void reset() { set(initial); }

        /** Sets the value only if it is currently still equal to its registered default. */
        public boolean setIfDefault(T next) {
            if (!Objects.equals(value, initial)) return false;
            return set(next);
        }

        /** Sets a string value only if the current value is blank. Returns false for non-string or non-blank values. */
        public boolean setIfBlank(T next) {
            if (!(value instanceof String s) || !s.isBlank()) return false;
            return set(next);
        }

        public Value<T> description(String description) {
            ensureOpen();
            entryBuilder.description(description != null ? description : "");
            settings.put(key, entryBuilder.build());
            return this;
        }

        public Value<T> searchTags(String... tags) {
            Objects.requireNonNull(tags, "tags");
            return searchTags(Arrays.asList(tags));
        }

        public Value<T> searchTags(List<String> tags) {
            ensureOpen();
            Objects.requireNonNull(tags, "tags");
            entryBuilder.searchTags(List.copyOf(tags));
            settings.put(key, entryBuilder.build());
            return this;
        }

        private boolean update(T next, boolean persist) {
            if (next == null || !valid.test(next)) return false;
            if (Objects.equals(value, next)) return true;
            var previous = document.get(key);
            document.add(key, codec.encode(next));
            try {
                if (!finished) needsInitialization = true;
                else if (batchDepth > 0) batchDirty = true;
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

    /** A non-persisted action button registered in SkyHub's UI. */
    public final class Action {
        private final String key;
        private final Runnable callback;
        private final SettingEntry.Builder entryBuilder;

        private Action(String key, Runnable callback, SettingEntry.Builder entryBuilder) {
            this.key = key;
            this.callback = callback;
            this.entryBuilder = entryBuilder;
        }

        public void trigger() {
            callback.run();
        }

        public Action description(String description) {
            ensureOpen();
            entryBuilder.description(description != null ? description : "");
            settings.put(key, entryBuilder.build());
            return this;
        }

        public Action searchTags(String... tags) {
            Objects.requireNonNull(tags, "tags");
            return searchTags(Arrays.asList(tags));
        }

        public Action searchTags(List<String> tags) {
            ensureOpen();
            Objects.requireNonNull(tags, "tags");
            entryBuilder.searchTags(List.copyOf(tags));
            settings.put(key, entryBuilder.build());
            return this;
        }
    }

    /** Scoped category/subcategory builder for registering organized native settings. */
    public final class Section {
        private final String category;
        private final String subcategory;

        private Section(String category, String subcategory) {
            this.category = category;
            this.subcategory = subcategory;
        }

        public Section subcategory(String subcategory) {
            if (subcategory == null || subcategory.isBlank()) {
                throw new IllegalArgumentException("Missing subcategory name");
            }
            String trimmed = subcategory.trim();
            String combined = this.subcategory.isEmpty() ? trimmed : this.subcategory + " \u203A " + trimmed;
            return new Section(category, combined);
        }

        public Section subcategory(String subcategory, Consumer<Section> define) {
            Objects.requireNonNull(define, "define").accept(subcategory(subcategory));
            return this;
        }

        public Value<Boolean> toggle(String key, String name, boolean initial) {
            return add(key, name, category, subcategory, SettingType.BOOLEAN, initial,
                v -> true, BOOLEAN_CODEC, b -> {});
        }

        public Value<Integer> integer(String key, String name, int initial, int min, int max) {
            return integer(key, name, initial, min, max, 1);
        }

        public Value<Integer> integer(String key, String name, int initial, int min, int max, int step) {
            if (min > max) throw new IllegalArgumentException("min > max for " + key);
            if (step <= 0) throw new IllegalArgumentException("step must be positive for " + key);
            return add(key, name, category, subcategory, SettingType.INT, initial,
                v -> v >= min && v <= max, INT_CODEC, b -> b.range(min, max, step));
        }

        public Value<Double> decimal(String key, String name, double initial, double min, double max) {
            return decimal(key, name, initial, min, max, 0.1);
        }

        public Value<Double> decimal(String key, String name, double initial, double min, double max, double step) {
            if (!Double.isFinite(min) || !Double.isFinite(max) || min > max) {
                throw new IllegalArgumentException("Invalid range for " + key);
            }
            if (!Double.isFinite(step) || step <= 0) {
                throw new IllegalArgumentException("step must be positive for " + key);
            }
            return add(key, name, category, subcategory, SettingType.DOUBLE, initial,
                v -> Double.isFinite(v) && v >= min && v <= max, DOUBLE_CODEC, b -> b.range(min, max, step));
        }

        public Value<Float> floating(String key, String name, float initial, float min, float max) {
            return floating(key, name, initial, min, max, 0.1f);
        }

        public Value<Float> floating(String key, String name, float initial, float min, float max, float step) {
            if (!Float.isFinite(min) || !Float.isFinite(max) || min > max) {
                throw new IllegalArgumentException("Invalid range for " + key);
            }
            if (!Float.isFinite(step) || step <= 0) {
                throw new IllegalArgumentException("step must be positive for " + key);
            }
            return add(key, name, category, subcategory, SettingType.FLOAT, initial,
                v -> Float.isFinite(v) && v >= min && v <= max, FLOAT_CODEC, b -> b.range(min, max, step));
        }

        public Value<String> text(String key, String name, String initial) {
            return text(key, name, initial, v -> true);
        }

        public Value<String> text(String key, String name, String initial, Predicate<String> validator) {
            Objects.requireNonNull(validator, "validator");
            return add(key, name, category, subcategory, SettingType.STRING, initial,
                validator, STRING_CODEC, b -> {});
        }

        public Value<String> secret(String key, String name, String initial) {
            return secret(key, name, initial, v -> true);
        }

        public Value<String> secret(String key, String name, String initial, Predicate<String> validator) {
            Objects.requireNonNull(validator, "validator");
            return add(key, name, category, subcategory, SettingType.STRING, initial,
                validator, STRING_CODEC, b -> b.secret(true));
        }

        public <E extends Enum<E>> Value<E> enumeration(String key, String name, E initial) {
            return enumeration(key, name, initial, e -> SettingEntry.formatIdentifier(e.name()));
        }

        public <E extends Enum<E>> Value<E> enumeration(String key, String name, E initial, Function<E, String> labeler) {
            Objects.requireNonNull(initial, "initial");
            Objects.requireNonNull(labeler, "labeler");
            Class<E> enumType = initial.getDeclaringClass();
            E[] constants = enumType.getEnumConstants();
            List<String> labels = new ArrayList<>(constants.length);
            List<Object> values = new ArrayList<>(constants.length);
            for (E constant : constants) {
                String label = labeler.apply(constant);
                labels.add(label != null && !label.isBlank() ? label : SettingEntry.formatIdentifier(constant.name()));
                values.add(constant);
            }
            return add(key, name, category, subcategory, SettingType.ENUM, enumType, initial,
                v -> true, enumCodec(enumType), b -> b.enumOptions(labels, values));
        }

        public Value<Integer> color(String key, String name, int initialArgb) {
            validateSetting(key, name);
            var builder = SettingEntry.builder()
                .modId(modId).modName(modName).id(modId + ":" + key)
                .name(name).category(category).subcategory(subcategory)
                .type(SettingType.COLOR);
            var value = new Value<>(key, initialArgb, v -> true, COLOR_CODEC, builder);
            builder.access(new SettingAccess() {
                @Override public Object get() { return value.get(); }
                @Override public Object defaultValue() { return initialArgb; }
                @Override public boolean set(Object next) {
                    if (next instanceof Integer i) return value.set(i);
                    if (next instanceof String s) {
                        Integer parsed = parseHexColor(s);
                        return parsed != null && value.set(parsed);
                    }
                    return false;
                }
            });
            settings.put(key, builder.build());
            return value;
        }

        public Action action(String key, String name, Runnable callback) {
            validateSetting(key, name);
            Objects.requireNonNull(callback, "callback");
            var builder = SettingEntry.builder()
                .modId(modId).modName(modName).id(modId + ":" + key)
                .name(name).category(category).subcategory(subcategory)
                .type(SettingType.ACTION)
                .access(new SettingAccess() {
                    @Override public Object get() { return Boolean.FALSE; }
                    @Override public boolean set(Object next) {
                        if (!Boolean.TRUE.equals(next)) return false;
                        callback.run();
                        return true;
                    }
                });
            settings.put(key, builder.build());
            return new Action(key, callback, builder);
        }
    }

    public Section category(String category) {
        if (category == null || category.isBlank()) {
            throw new IllegalArgumentException("Missing category name");
        }
        return new Section(category.trim(), "");
    }

    public NativeConfig category(String category, Consumer<Section> define) {
        Objects.requireNonNull(define, "define").accept(category(category));
        return this;
    }

    private void ensureOpen() {
        if (finished) throw new IllegalStateException("Registration is closed");
    }

    private void validateSetting(String key, String name) {
        ensureOpen();
        if (key == null || !key.matches("[a-zA-Z0-9_.-]+") || settings.containsKey(key)) {
            throw new IllegalArgumentException("Invalid or duplicate key: " + key);
        }
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Missing name for " + key);
    }

    @SuppressWarnings("unchecked")
    private <T> Value<T> add(String key, String name, String category, String subcategory, SettingType type,
                             T initial, Predicate<T> valid, Codec<T> codec, Consumer<SettingEntry.Builder> options) {
        return add(key, name, category, subcategory, type, (Class<T>) Objects.requireNonNull(initial).getClass(),
            initial, valid, codec, options);
    }

    private <T> Value<T> add(String key, String name, String category, String subcategory, SettingType type,
                             Class<T> valueType, T initial, Predicate<T> valid, Codec<T> codec,
                             Consumer<SettingEntry.Builder> options) {
        validateSetting(key, name);
        var builder = SettingEntry.builder()
            .modId(modId).modName(modName).id(modId + ":" + key)
            .name(name).category(category).subcategory(subcategory)
            .type(type);
        var value = new Value<>(key, initial, valid, codec, builder);
        builder.access(new SettingAccess() {
            @Override public Object get() { return value.get(); }
            @Override public Object defaultValue() { return initial; }
            @Override
            public boolean set(Object next) {
                return valueType.isInstance(next) && value.set(valueType.cast(next));
            }
        });
        options.accept(builder);
        settings.put(key, builder.build());
        return value;
    }

    public Value<Boolean> toggle(String key, String name, boolean initial) {
        return general.toggle(key, name, initial);
    }

    public Value<Integer> integer(String key, String name, int initial, int min, int max) {
        return general.integer(key, name, initial, min, max);
    }

    public Value<Integer> integer(String key, String name, int initial, int min, int max, int step) {
        return general.integer(key, name, initial, min, max, step);
    }

    public Value<Double> decimal(String key, String name, double initial, double min, double max) {
        return general.decimal(key, name, initial, min, max);
    }

    public Value<Double> decimal(String key, String name, double initial, double min, double max, double step) {
        return general.decimal(key, name, initial, min, max, step);
    }

    public Value<Float> floating(String key, String name, float initial, float min, float max) {
        return general.floating(key, name, initial, min, max);
    }

    public Value<Float> floating(String key, String name, float initial, float min, float max, float step) {
        return general.floating(key, name, initial, min, max, step);
    }

    public Value<String> text(String key, String name, String initial) {
        return general.text(key, name, initial);
    }

    public Value<String> text(String key, String name, String initial, Predicate<String> validator) {
        return general.text(key, name, initial, validator);
    }

    public Value<String> secret(String key, String name, String initial) {
        return general.secret(key, name, initial);
    }

    public Value<String> secret(String key, String name, String initial, Predicate<String> validator) {
        return general.secret(key, name, initial, validator);
    }

    public <E extends Enum<E>> Value<E> enumeration(String key, String name, E initial) {
        return general.enumeration(key, name, initial);
    }

    public <E extends Enum<E>> Value<E> enumeration(String key, String name, E initial, Function<E, String> labeler) {
        return general.enumeration(key, name, initial, labeler);
    }

    public Value<Integer> color(String key, String name, int initialArgb) {
        return general.color(key, name, initialArgb);
    }

    public Action action(String key, String name, Runnable callback) {
        return general.action(key, name, callback);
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
        var enabled = add(key + ".enabled", name + " enabled", category, "", SettingType.BOOLEAN, true,
            v -> true, BOOLEAN_CODEC, b -> {});
        var left = coordinate(key + ".x", name + " X", category, x);
        var top = coordinate(key + ".y", name + " Y", category, y);
        var zoom = add(key + ".scale", name + " scale", category, "", SettingType.DOUBLE, scale,
            NativeConfig::validScale, DOUBLE_CODEC, b -> b.range(0.25, 4, 0.01));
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
        return add(key, name, category, "", SettingType.INT, initial, NativeConfig::validCoordinate,
            INT_CODEC, b -> b.range(-32768, 32767, 1));
    }
}
