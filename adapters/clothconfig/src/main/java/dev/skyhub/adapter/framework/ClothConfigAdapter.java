package dev.skyhub.adapter.framework;

import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.Reflect;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tier-1 Framework Fallback Adapter for Cloth Config / AutoConfig (me.shedaniel.autoconfig).
 * Reads registered ConfigHolder instances from AutoConfig.holders and recursively indexes
 * annotated config fields for any mod not already covered by a higher-priority adapter.
 */
public final class ClothConfigAdapter implements ModAdapter {
    private static final String AUTO_CONFIG_CLASS = "me.shedaniel.autoconfig.AutoConfig";

    @Override
    public String name() {
        return "Cloth Config";
    }

    @Override
    public int priority() {
        return 70;
    }

    @Override
    public void collect(AdapterContext ctx) {
        Class<?> autoConfigClass = Reflect.findClass(AUTO_CONFIG_CLASS);
        if (autoConfigClass == null) return;

        Object holdersObj = Reflect.getStaticField(autoConfigClass, "holders");
        if (!(holdersObj instanceof Map<?, ?> holders)) return;

        for (Map.Entry<?, ?> entry : holders.entrySet()) {
            if (!(entry.getKey() instanceof Class<?> cfgClass) || entry.getValue() == null) continue;
            Object holder = entry.getValue();

            String modId = resolveModId(cfgClass);
            if (modId == null || modId.isBlank() || "skyhub".equals(modId)) continue;
            if (ctx.hasIndexedSettingsFor(modId)) continue;

            try {
                Object configObj = Reflect.invoke(holder, "getConfig");
                if (configObj == null) continue;

                ModEntry mod = ctx.getOrCreateMod(modId);
                Runnable saveHook = () -> Reflect.invoke(holder, "save");

                Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
                int added = collectObject(ctx, mod, configObj, "General", "", visited, saveHook, 0);
                if (added > 0) {
                    ctx.markHealthy(modId, name(), added + " settings indexed via Cloth Config");
                }
            } catch (Throwable t) {
                ctx.reportFailure(modId, name(), t);
            }
        }
    }

    int collectObject(
        AdapterContext ctx,
        ModEntry mod,
        Object obj,
        String category,
        String subcategory,
        Set<Object> visited,
        Runnable saveHook,
        int depth
    ) {
        if (obj == null || depth > 4 || !visited.add(obj)) return 0;

        int added = 0;
        for (Field f : obj.getClass().getDeclaredFields()) {
            int mods = f.getModifiers();
            if (Modifier.isStatic(mods) || Modifier.isTransient(mods) || Modifier.isFinal(mods) || f.isSynthetic()) {
                continue;
            }
            if (hasAnnotation(f, "Excluded")) continue;

            try {
                f.setAccessible(true);
                String fieldCat = resolveCategoryAnnotation(f, category);
                String label = SettingEntry.formatIdentifier(f.getName());
                boolean isColor = hasAnnotation(f, "ColorPicker");

                Class<?> type = f.getType();
                SettingType settingType = mapType(type, isColor);
                if (settingType != null) {
                    double min = 0.0;
                    double max = 100.0;
                    Annotation bounded = findAnnotation(f, "BoundedDiscrete");
                    if (bounded != null) {
                        Object bMin = Reflect.invoke(bounded, "min");
                        Object bMax = Reflect.invoke(bounded, "max");
                        if (bMin instanceof Number n) min = n.doubleValue();
                        if (bMax instanceof Number n) max = n.doubleValue();
                        if (max <= min) max = min + 100.0;
                    }
                    double step = settingType == SettingType.INT ? 1.0 : Math.max(0.05, (max - min) / 100.0);

                    List<String> enumLabels = List.of();
                    List<Object> enumValues = List.of();
                    if (settingType == SettingType.ENUM) {
                        Object[] constants = type.getEnumConstants();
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
                        .id(mod.modId() + ":cloth:" + fieldCat + ":" + subcategory + ":" + f.getName())
                        .modId(mod.modId())
                        .modName(mod.displayName())
                        .category(fieldCat)
                        .subcategory(subcategory)
                        .name(label)
                        .searchTags(List.of("cloth", f.getName()))
                        .type(settingType)
                        .range(min, max, step)
                        .enumOptions(enumLabels, enumValues)
                        .access(new SettingAccess() {
                            @Override public Object get() {
                                try { return f.get(obj); } catch (Throwable ignored) { return null; }
                            }
                            @Override public boolean set(Object v) {
                                try {
                                    f.set(obj, coerce(type, v));
                                    return true;
                                } catch (Throwable ignored) {
                                    return false;
                                }
                            }
                            @Override public void save() { saveHook.run(); }
                        })
                        .build());
                    added++;
                } else if (hasAnnotation(f, "CollapsibleObject") || hasAnnotation(f, "TransitiveObject")) {
                    Object nested = f.get(obj);
                    if (nested != null) {
                        String nextSub = subcategory.isEmpty() ? label : (subcategory + " / " + label);
                        added += collectObject(ctx, mod, nested, fieldCat, nextSub, visited, saveHook, depth + 1);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return added;
    }

    private static String resolveModId(Class<?> cfgClass) {
        Annotation ann = findAnnotation(cfgClass.getAnnotations(), "Config");
        if (ann != null) {
            Object nameObj = Reflect.invoke(ann, "name");
            if (nameObj instanceof String s && !s.isBlank()) return s;
        }
        return null;
    }

    private static String resolveCategoryAnnotation(Field f, String fallback) {
        Annotation ann = findAnnotation(f, "Category");
        if (ann != null) {
            Object val = Reflect.invoke(ann, "value");
            if (val instanceof String s && !s.isBlank()) {
                return SettingEntry.formatIdentifier(s);
            }
        }
        return fallback;
    }

    private static boolean hasAnnotation(Field f, String simpleName) {
        return findAnnotation(f, simpleName) != null;
    }

    private static Annotation findAnnotation(Field f, String simpleName) {
        return findAnnotation(f.getAnnotations(), simpleName);
    }

    private static Annotation findAnnotation(Annotation[] annotations, String simpleName) {
        for (Annotation a : annotations) {
            if (a.annotationType().getSimpleName().equals(simpleName)) {
                return a;
            }
        }
        return null;
    }

    private static SettingType mapType(Class<?> cls, boolean isColor) {
        if (isColor) return SettingType.COLOR;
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
        if ((target == Short.class || target == short.class) && value instanceof Number n) return n.shortValue();
        if ((target == Byte.class || target == byte.class) && value instanceof Number n) return n.byteValue();
        if (target == String.class) return String.valueOf(value);
        return value;
    }
}
