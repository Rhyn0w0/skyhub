package dev.skyhub.adapter.framework;

import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.Reflect;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.minecraft.client.gui.screens.Screen;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tier-1 Framework Fallback Adapter for YetAnotherConfigLib v3 (dev.isxander.yacl3).
 * Inspects ModMenu config screen factories for mods not already indexed by a mod-specific adapter;
 * when a factory produces a YACLScreen, extracts its YetAnotherConfigLib categories, groups,
 * options, bindings, controllers, and saveFunction without opening the screen.
 * Covers BtrBz, Modern Warp Menu, Bazaar Utils, Compacting, Zoomify, Debugify, and other YACL mods.
 */
public final class YaclAdapter implements ModAdapter {
    private static final String YACL_SCREEN_CLASS = "dev.isxander.yacl3.gui.YACLScreen";

    @Override
    public String name() {
        return "YACL";
    }

    @Override
    public int priority() {
        return 65;
    }

    @Override
    public void collect(AdapterContext ctx) {
        Class<?> yaclScreenClass = Reflect.findClass(YACL_SCREEN_CLASS);
        if (yaclScreenClass == null) return;

        Map<String, Object> factories = discoverModMenuFactories();
        for (Map.Entry<String, Object> entry : factories.entrySet()) {
            String modId = entry.getKey();
            if ("skyhub".equals(modId) || "yet_another_config_lib_v3".equals(modId)) continue;
            if (ctx.hasIndexedSettingsFor(modId)) continue;

            try {
                Object screen = Reflect.invoke(entry.getValue(), "create", (Screen) null);
                if (screen == null || !yaclScreenClass.isInstance(screen)) continue;

                Object yaclConfig = Reflect.getField(screen, "config");
                if (yaclConfig == null) continue;

                ModEntry mod = ctx.getOrCreateMod(modId);
                Object saveObj = Reflect.invoke(yaclConfig, "saveFunction");
                Runnable saveHook = saveObj instanceof Runnable r ? r : () -> {};

                int added = collectYaclConfig(ctx, mod, yaclConfig, saveHook);
                if (added > 0) {
                    ctx.markHealthy(modId, name(), added + " settings indexed via YACL");
                }
            } catch (Throwable ignored) {
                // Single mod's ModMenu factory failing or requiring in-world context never breaks others
            }
        }
    }

    int collectYaclConfig(AdapterContext ctx, ModEntry mod, Object yaclConfig, Runnable saveHook) {
        Object catsObj = Reflect.invoke(yaclConfig, "categories");
        if (!(catsObj instanceof Collection<?> categories)) return 0;

        int added = 0;
        for (Object cat : categories) {
            if (cat == null) continue;
            String catName = Reflect.extractText(Reflect.invoke(cat, "name"));
            if (catName.isBlank()) catName = "General";

            Object groupsObj = Reflect.invoke(cat, "groups");
            if (!(groupsObj instanceof Collection<?> groups)) continue;

            for (Object group : groups) {
                if (group == null) continue;
                String groupName = Reflect.extractText(Reflect.invoke(group, "name"));
                Object optionsObj = Reflect.invoke(group, "options");
                if (!(optionsObj instanceof Collection<?> options)) continue;

                for (Object option : options) {
                    if (option == null) continue;
                    try {
                        if (collectOption(ctx, mod, catName, groupName, option, saveHook)) {
                            added++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return added;
    }

    private boolean collectOption(
        AdapterContext ctx,
        ModEntry mod,
        String categoryName,
        String groupName,
        Object option,
        Runnable saveHook
    ) {
        if (Boolean.FALSE.equals(Reflect.invoke(option, "available"))) return false;

        Object binding = Reflect.invoke(option, "binding");
        if (binding == null) return false;

        Object currentVal = Reflect.invoke(binding, "getValue");
        Object defaultVal = Reflect.invoke(binding, "defaultValue");
        Object sample = currentVal != null ? currentVal : defaultVal;
        if (sample == null) return false;

        Object controller = Reflect.invoke(option, "controller");
        String ctrlName = controller != null ? controller.getClass().getSimpleName() : "";

        Class<?> valueClass = sample.getClass();
        SettingType type = mapType(valueClass, ctrlName);
        if (type == null) return false;

        String name = Reflect.extractText(Reflect.invoke(option, "name"));
        if (name.isBlank()) return false;

        String desc = "";
        Object descObj = Reflect.invoke(option, "description");
        if (descObj != null) {
            desc = Reflect.extractText(Reflect.invoke(descObj, "text"));
        }

        double min = 0.0;
        double max = 100.0;
        double step = type == SettingType.INT ? 1.0 : 0.1;
        if (controller != null && (type == SettingType.INT || type == SettingType.FLOAT || type == SettingType.DOUBLE)) {
            Object rMin = Reflect.invoke(controller, "min");
            Object rMax = Reflect.invoke(controller, "max");
            Object rStep = Reflect.invoke(controller, "interval");
            if (rStep == null) rStep = Reflect.invoke(controller, "step");
            if (rMin instanceof Number n) min = n.doubleValue();
            if (rMax instanceof Number n) max = n.doubleValue();
            if (rStep instanceof Number n && n.doubleValue() > 0) step = n.doubleValue();
            if (max <= min) max = min + 100.0;
        }

        List<String> enumLabels = List.of();
        List<Object> enumValues = List.of();
        if (type == SettingType.ENUM && valueClass.isEnum()) {
            Object[] constants = valueClass.getEnumConstants();
            if (constants == null || constants.length == 0) return false;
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
            .id(mod.modId() + ":yacl:" + categoryName + ":" + groupName + ":" + name)
            .modId(mod.modId())
            .modName(mod.displayName())
            .category(categoryName)
            .subcategory(groupName)
            .name(name)
            .description(desc)
            .searchTags(List.of("yacl", mod.modId()))
            .type(type)
            .range(min, max, step)
            .enumOptions(enumLabels, enumValues)
            .access(new SettingAccess() {
                @Override public Object get() {
                    Object v = Reflect.invoke(binding, "getValue");
                    return v instanceof Color c ? c.getRGB() : v;
                }
                @Override public boolean set(Object v) {
                    Object coerced = coerce(valueClass, v);
                    if (coerced == null) return false;
                    Reflect.invoke(binding, "setValue", coerced);
                    return true;
                }
                @Override public Object defaultValue() {
                    Object d = Reflect.invoke(binding, "defaultValue");
                    return d instanceof Color c ? c.getRGB() : d;
                }
                @Override public void save() { saveHook.run(); }
            })
            .build());
        return true;
    }

    private static Map<String, Object> discoverModMenuFactories() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            var containers = FabricLoader.getInstance().getEntrypointContainers("modmenu", Object.class);
            for (EntrypointContainer<Object> container : containers) {
                String ownerId = container.getProvider().getMetadata().getId();
                if ("skyhub".equals(ownerId)) continue;
                try {
                    Object api = container.getEntrypoint();
                    if (api == null) continue;

                    Object factory = Reflect.invoke(api, "getModConfigScreenFactory");
                    if (factory != null) {
                        result.putIfAbsent(ownerId, factory);
                    }
                    Object providedObj = Reflect.invoke(api, "getProvidedConfigScreenFactories");
                    if (providedObj instanceof Map<?, ?> provided) {
                        for (Map.Entry<?, ?> pe : provided.entrySet()) {
                            if (pe.getKey() instanceof String targetId && pe.getValue() != null && !"skyhub".equals(targetId)) {
                                result.putIfAbsent(targetId, pe.getValue());
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static SettingType mapType(Class<?> cls, String ctrlName) {
        if (Color.class.isAssignableFrom(cls) || ctrlName.contains("Color") || ctrlName.contains("Colour")) return SettingType.COLOR;
        if (cls == Boolean.class || cls == boolean.class) return SettingType.BOOLEAN;
        if (cls == Integer.class || cls == int.class || cls == Long.class || cls == long.class) return SettingType.INT;
        if (cls == Float.class || cls == float.class) return SettingType.FLOAT;
        if (cls == Double.class || cls == double.class) return SettingType.DOUBLE;
        if (cls == String.class) return SettingType.STRING;
        if (cls.isEnum()) return SettingType.ENUM;
        return null;
    }

    private static Object coerce(Class<?> target, Object value) {
        if (value == null) return null;
        if (Color.class.isAssignableFrom(target) && value instanceof Number n) return new Color(n.intValue(), true);
        if (target == Boolean.class || target == boolean.class) return Boolean.TRUE.equals(value);
        if ((target == Integer.class || target == int.class) && value instanceof Number n) return n.intValue();
        if ((target == Long.class || target == long.class) && value instanceof Number n) return n.longValue();
        if ((target == Float.class || target == float.class) && value instanceof Number n) return n.floatValue();
        if ((target == Double.class || target == double.class) && value instanceof Number n) return n.doubleValue();
        if (target == String.class) return String.valueOf(value);
        return value;
    }
}
