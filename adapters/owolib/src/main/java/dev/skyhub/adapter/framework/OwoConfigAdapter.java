package dev.skyhub.adapter.framework;

import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.Reflect;
import net.minecraft.client.gui.screens.Screen;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Tier-1 Framework Fallback Adapter for owo-lib Config (io.wispforest.owo.config).
 * Discovers registered owo ConfigScreen providers, extracts their ConfigWrapper,
 * and indexes all boolean, numeric, string, enum, and color options.
 */
public final class OwoConfigAdapter implements ModAdapter {
    private static final String PROVIDERS_CLASS = "io.wispforest.owo.config.ui.ConfigScreenProviders";

    @Override
    public String name() {
        return "owo-lib";
    }

    @Override
    public int priority() {
        return 75;
    }

    @Override
    public void collect(AdapterContext ctx) {
        Class<?> providersClass = Reflect.findClass(PROVIDERS_CLASS);
        if (providersClass == null) return;

        Object mapObj = Reflect.getStaticField(providersClass, "OWO_SCREEN_PROVIDERS");
        if (!(mapObj instanceof Map<?, ?> providers)) return;

        for (Map.Entry<?, ?> entry : providers.entrySet()) {
            if (!(entry.getKey() instanceof String modId) || !(entry.getValue() instanceof Function<?, ?> fn)) continue;
            if ("skyhub".equals(modId) || "owo".equals(modId)) continue;
            if (ctx.hasIndexedSettingsFor(modId)) continue;

            try {
                @SuppressWarnings("unchecked")
                Function<Screen, Object> factory = (Function<Screen, Object>) fn;
                Object screen = factory.apply(null);
                if (screen == null) continue;

                Object wrapper = Reflect.getField(screen, "config");
                if (wrapper == null) continue;

                ModEntry mod = ctx.getOrCreateMod(modId);
                Runnable saveHook = () -> Reflect.invoke(wrapper, "save");

                int added = collectWrapper(ctx, mod, wrapper, saveHook);
                if (added > 0) {
                    ctx.markHealthy(modId, name(), added + " settings indexed via owo-lib");
                }
            } catch (Throwable ignored) {
            }
        }
    }

    int collectWrapper(AdapterContext ctx, ModEntry mod, Object wrapper, Runnable saveHook) {
        Object optionsObj = Reflect.invoke(wrapper, "allOptions");
        if (!(optionsObj instanceof Map<?, ?> options)) return 0;

        int added = 0;
        for (Object opt : options.values()) {
            if (opt == null) continue;
            try {
                Object clazzObj = Reflect.invoke(opt, "clazz");
                if (!(clazzObj instanceof Class<?> valueClass)) continue;

                SettingType type = mapType(valueClass);
                if (type == null) continue;

                Object keyObj = Reflect.invoke(opt, "key");
                String keyStr = keyObj != null ? String.valueOf(Reflect.invoke(keyObj, "asString")) : "";
                Object pathObj = keyObj != null ? Reflect.invoke(keyObj, "path") : null;

                String category = "General";
                String subcategory = "";
                String name = SettingEntry.formatIdentifier(keyObj != null ? String.valueOf(Reflect.invoke(keyObj, "name")) : keyStr);
                if (pathObj instanceof String[] parts && parts.length > 1) {
                    category = SettingEntry.formatIdentifier(parts[0]);
                    if (parts.length > 2) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 1; i < parts.length - 1; i++) {
                            if (!sb.isEmpty()) sb.append(" / ");
                            sb.append(SettingEntry.formatIdentifier(parts[i]));
                        }
                        subcategory = sb.toString();
                    }
                    name = SettingEntry.formatIdentifier(parts[parts.length - 1]);
                }

                List<String> enumLabels = List.of();
                List<Object> enumValues = List.of();
                if (type == SettingType.ENUM && valueClass.isEnum()) {
                    Object[] constants = valueClass.getEnumConstants();
                    if (constants == null || constants.length == 0) continue;
                    List<String> labels = new ArrayList<>(constants.length);
                    List<Object> values = new ArrayList<>(constants.length);
                    for (Object c : constants) {
                        values.add(c);
                        labels.add(SettingEntry.formatIdentifier(c instanceof Enum<?> e ? e.name() : c.toString()));
                    }
                    enumLabels = labels;
                    enumValues = values;
                }

                ctx.addSetting(SettingEntry.builder()
                    .id(mod.modId() + ":owo:" + keyStr)
                    .modId(mod.modId())
                    .modName(mod.displayName())
                    .category(category)
                    .subcategory(subcategory)
                    .name(name)
                    .searchTags(List.of("owo", keyStr))
                    .type(type)
                    .range(0.0, type == SettingType.INT ? 100.0 : 10.0, type == SettingType.INT ? 1.0 : 0.1)
                    .enumOptions(enumLabels, enumValues)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(opt, "value"); }
                        @Override public boolean set(Object v) {
                            Object coerced = coerce(valueClass, v);
                            if (coerced == null) return false;
                            Reflect.invoke(opt, "set", coerced);
                            return true;
                        }
                        @Override public Object defaultValue() { return Reflect.invoke(opt, "defaultValue"); }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                added++;
            } catch (Throwable ignored) {
            }
        }
        return added;
    }

    private static SettingType mapType(Class<?> cls) {
        if (cls == Boolean.class || cls == boolean.class) return SettingType.BOOLEAN;
        if (cls == Integer.class || cls == int.class || cls == Long.class || cls == long.class
            || cls == Short.class || cls == short.class || cls == Byte.class || cls == byte.class) return SettingType.INT;
        if (cls == Float.class || cls == float.class) return SettingType.FLOAT;
        if (cls == Double.class || cls == double.class) return SettingType.DOUBLE;
        if (cls == String.class) return SettingType.STRING;
        if (cls.isEnum()) return SettingType.ENUM;
        return null;
    }

    private static Object coerce(Class<?> target, Object value) {
        if (value == null) return null;
        if (target == Boolean.class || target == boolean.class) return Boolean.TRUE.equals(value);
        if ((target == Integer.class || target == int.class) && value instanceof Number n) return n.intValue();
        if ((target == Long.class || target == long.class) && value instanceof Number n) return n.longValue();
        if ((target == Float.class || target == float.class) && value instanceof Number n) return n.floatValue();
        if ((target == Double.class || target == double.class) && value instanceof Number n) return n.doubleValue();
        if (target == String.class) return String.valueOf(value);
        return value;
    }
}
