package dev.skyhub.adapter.framework;

import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.Reflect;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.awt.Color;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tier-1 Framework Adapter for OneConfig v1 (org.polyfrost.oneconfig.api.config.v1).
 * Covers Chatting, ChatTweaks, Polydium, and other OneConfig v1 mods via reflection.
 */
public final class OneConfigAdapter implements ModAdapter {
    private static final String CONFIG_MANAGER_CLASS = "org.polyfrost.oneconfig.api.config.v1.ConfigManager";
    private static final String TREE_CLASS = "org.polyfrost.oneconfig.api.config.v1.Tree";
    private static final String PROPERTY_CLASS = "org.polyfrost.oneconfig.api.config.v1.Property";
    private static final String POLY_COLOR_CLASS = "org.polyfrost.compose.render.PolyColor";

    private static final Set<String> SKIPPED_IDS = Set.of(
        "oneconfig", "oneconfigv1", "internal", "profiles", "polycompose"
    );

    @Override
    public String name() {
        return "OneConfig";
    }

    @Override
    public int priority() {
        return 65;
    }

    @Override
    public void collect(AdapterContext ctx) {
        Class<?> managerClass = Reflect.findClass(CONFIG_MANAGER_CLASS);
        Class<?> treeClass = Reflect.findClass(TREE_CLASS);
        Class<?> propertyClass = Reflect.findClass(PROPERTY_CLASS);
        if (managerClass == null || treeClass == null || propertyClass == null) {
            return;
        }

        Object activeManager = Reflect.invokeStatic(managerClass, "active");
        if (activeManager == null) {
            return;
        }
        Object backupManager = Reflect.invokeStatic(managerClass, "backup");

        Object treesObj = Reflect.invoke(activeManager, "trees");
        if (!(treesObj instanceof Collection<?> trees)) {
            return;
        }

        Map<String, String> modLookup = buildLoadedModLookup();

        for (Object tree : trees) {
            if (tree == null || !treeClass.isInstance(tree)) continue;

            String treeId = stringOrEmpty(Reflect.invoke(tree, "getID"));
            String modId = resolveModId(tree, treeId, modLookup);
            if (modId == null || SKIPPED_IDS.contains(modId)) continue;
            if (ctx.hasIndexedSettingsFor(modId)) continue;

            try {
                ModEntry mod = ctx.getOrCreateMod(modId);
                Object backupTree = (backupManager != null && !treeId.isBlank())
                    ? Reflect.invoke(backupManager, "get", treeId)
                    : null;

                int before = ctx.settings().size();
                Runnable saveHook = () -> {
                    try {
                        Reflect.invoke(activeManager, "save", tree);
                    } catch (Throwable ignored) {
                    }
                };

                traverseTree(ctx, mod, tree, backupTree, treeClass, propertyClass, "", "", saveHook, 0);

                int added = ctx.settings().size() - before;
                if (added > 0) {
                    ctx.markHealthy(modId, name(), added + " settings indexed via OneConfig");
                }
            } catch (Throwable t) {
                ctx.reportFailure(modId, name(), t);
            }
        }
    }

    private void traverseTree(
        AdapterContext ctx,
        ModEntry mod,
        Object nodeTree,
        Object backupTree,
        Class<?> treeClass,
        Class<?> propertyClass,
        String parentCategory,
        String pathPrefix,
        Runnable saveHook,
        int depth
    ) {
        if (nodeTree == null || depth > 8) return;

        Object mapObj = Reflect.getField(nodeTree, "map");
        if (!(mapObj instanceof Map<?, ?> children)) return;

        for (Map.Entry<?, ?> entry : children.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object child = entry.getValue();
            if (child == null) continue;

            String childPath = pathPrefix.isEmpty() ? key : pathPrefix + "." + key;

            if (treeClass.isInstance(child)) {
                String subTitle = extractNodeText(Reflect.invoke(child, "getTitle"));
                if (subTitle.isBlank()) subTitle = SettingEntry.formatIdentifier(key);
                String nextCat = parentCategory.isEmpty() ? subTitle : parentCategory;
                Object backupChild = backupTree != null ? Reflect.invoke(backupTree, "get", key) : null;
                traverseTree(ctx, mod, child, backupChild, treeClass, propertyClass, nextCat, childPath, saveHook, depth + 1);
            } else if (propertyClass.isInstance(child)) {
                Object backupProp = backupTree != null ? Reflect.invoke(backupTree, "get", key) : null;
                collectProperty(ctx, mod, child, backupProp, parentCategory, childPath, saveHook);
            }
        }
    }

    private void collectProperty(
        AdapterContext ctx,
        ModEntry mod,
        Object prop,
        Object backupProp,
        String fallbackCategory,
        String propPath,
        Runnable saveHook
    ) {
        Object metaObj = Reflect.invoke(prop, "getMetadata");
        Map<?, ?> meta = metaObj instanceof Map<?, ?> m ? m : Map.of();

        if (Boolean.TRUE.equals(meta.get("hidden"))) return;

        Object typeObj = Reflect.getField(prop, "type");
        if (!(typeObj instanceof Class<?> valueClass)) return;

        Object currentVal = Reflect.invoke(prop, "get");
        List<String> optionLabels = extractStringList(meta.get("options"));
        if (optionLabels.isEmpty()) {
            optionLabels = extractStringList(meta.get("labels"));
        }

        SettingType settingType = mapType(valueClass, currentVal, optionLabels);
        if (settingType == null) return;

        String propId = stringOrEmpty(Reflect.invoke(prop, "getID"));
        String title = extractNodeText(Reflect.invoke(prop, "getTitle"));
        if (title.isBlank()) title = extractNodeText(meta.get("title"));
        if (title.isBlank()) title = SettingEntry.formatIdentifier(propId.isBlank() ? propPath : propId);

        String desc = extractNodeText(Reflect.getField(prop, "description"));
        if (desc.isBlank()) desc = extractNodeText(meta.get("description"));

        String category = extractNodeText(meta.get("category"));
        if (category.isBlank()) category = fallbackCategory.isBlank() ? "General" : fallbackCategory;
        String subcategory = extractNodeText(meta.get("subcategory"));

        double min = toDouble(meta.get("min"), 0.0);
        double max = toDouble(meta.get("max"), 100.0);
        double step = toDouble(meta.get("step"), settingType == SettingType.INT ? 1.0 : 0.1);
        if (step <= 0.0) step = settingType == SettingType.INT ? 1.0 : 0.1;
        if (max <= min) {
            min = 0.0;
            max = 100.0;
        }

        List<String> enumLabels = List.of();
        List<Object> enumValues = List.of();
        if (settingType == SettingType.ENUM) {
            if (valueClass.isEnum()) {
                Object[] constants = valueClass.getEnumConstants();
                if (constants == null || constants.length == 0) return;
                List<String> labels = new ArrayList<>(constants.length);
                List<Object> values = new ArrayList<>(constants.length);
                for (int i = 0; i < constants.length; i++) {
                    values.add(constants[i]);
                    if (i < optionLabels.size() && !optionLabels.get(i).isBlank()) {
                        labels.add(optionLabels.get(i));
                    } else {
                        labels.add(SettingEntry.formatIdentifier(constants[i].toString()));
                    }
                }
                enumLabels = labels;
                enumValues = values;
            } else if (!optionLabels.isEmpty()) {
                List<Object> indices = new ArrayList<>(optionLabels.size());
                for (int i = 0; i < optionLabels.size(); i++) {
                    indices.add(i);
                }
                enumLabels = optionLabels;
                enumValues = indices;
            } else {
                return;
            }
        }

        Object initialDefault = backupProp != null ? Reflect.invoke(backupProp, "get") : currentVal;
        Object unwrappedDefault = unwrapValue(initialDefault, settingType);

        SettingAccess access = new SettingAccess() {
            @Override
            public Object get() {
                return unwrapValue(Reflect.invoke(prop, "get"), settingType);
            }

            @Override
            public boolean set(Object value) {
                Object coerced = coerceValue(valueClass, value, settingType);
                Reflect.invoke(prop, "set", coerced);
                return true;
            }

            @Override
            public Object defaultValue() {
                return unwrappedDefault;
            }

            @Override
            public void save() {
                saveHook.run();
            }
        };

        String canonicalModPath = SettingEntry.computeModulePath(mod.modId(), mod.displayName(), category, subcategory);
        String canonicalSetPath = SettingEntry.computeSettingPath(canonicalModPath, propId.isBlank() ? title : propId);

        ctx.addSetting(SettingEntry.builder()
            .id(mod.modId() + ":oc:" + propPath)
            .modId(mod.modId())
            .modName(mod.displayName())
            .category(category)
            .subcategory(subcategory)
            .modulePath(canonicalModPath)
            .settingPath(canonicalSetPath)
            .name(title)
            .description(desc)
            .searchTags(List.of("oneconfig", category, subcategory, propId))
            .type(settingType)
            .range(min, max, step)
            .enumOptions(enumLabels, enumValues)
            .access(access)
            .build());
    }

    private static SettingType mapType(Class<?> valueClass, Object currentVal, List<String> optionLabels) {
        if (valueClass == Boolean.class || valueClass == boolean.class) return SettingType.BOOLEAN;
        if ((valueClass == Integer.class || valueClass == int.class) && !optionLabels.isEmpty()) {
            return SettingType.ENUM;
        }
        if (valueClass == Integer.class || valueClass == int.class || valueClass == Long.class || valueClass == long.class) {
            return SettingType.INT;
        }
        if (valueClass == Float.class || valueClass == float.class) return SettingType.FLOAT;
        if (valueClass == Double.class || valueClass == double.class) return SettingType.DOUBLE;
        if (valueClass == String.class) return SettingType.STRING;
        if (valueClass == Color.class || isPolyColorClass(valueClass) || (currentVal != null && isPolyColorClass(currentVal.getClass()))) {
            return SettingType.COLOR;
        }
        if (valueClass.isEnum()) return SettingType.ENUM;
        return null;
    }

    private static boolean isPolyColorClass(Class<?> cls) {
        return cls != null && POLY_COLOR_CLASS.equals(cls.getName());
    }

    private static Object unwrapValue(Object val, SettingType type) {
        if (val == null) return null;
        if (type == SettingType.COLOR) {
            if (val instanceof Color c) return c.getRGB();
            if (isPolyColorClass(val.getClass())) {
                Object raw = Reflect.invoke(val, "getRawArgb");
                if (raw instanceof Number n) return n.intValue();
                Object argb = Reflect.invoke(val, "getArgb");
                if (argb instanceof Number n) return n.intValue();
            }
        }
        return val;
    }

    private static Object coerceValue(Class<?> target, Object value, SettingType type) {
        if (value == null) return null;
        if (type == SettingType.COLOR && value instanceof Number n) {
            int argb = n.intValue();
            if (target == Color.class) {
                return new Color(argb, true);
            }
            if (isPolyColorClass(target)) {
                try {
                    Constructor<?> ctor = target.getConstructor(int.class);
                    return ctor.newInstance(argb);
                } catch (Throwable ignored) {
                }
            }
        }
        if ((target == Integer.class || target == int.class) && value instanceof Number n) return n.intValue();
        if ((target == Long.class || target == long.class) && value instanceof Number n) return n.longValue();
        if ((target == Float.class || target == float.class) && value instanceof Number n) return n.floatValue();
        if ((target == Double.class || target == double.class) && value instanceof Number n) return n.doubleValue();
        return value;
    }

    private static Map<String, String> buildLoadedModLookup() {
        Map<String, String> lookup = new HashMap<>();
        for (ModContainer container : FabricLoader.getInstance().getAllMods()) {
            String id = container.getMetadata().getId();
            String name = container.getMetadata().getName();
            lookup.put(id.toLowerCase(Locale.ROOT), id);
            lookup.put(normalizeKey(id), id);
            if (name != null && !name.isBlank()) {
                lookup.put(normalizeKey(name), id);
            }
        }
        return lookup;
    }

    private static String resolveModId(Object tree, String treeId, Map<String, String> modLookup) {
        Object metaObj = Reflect.invoke(tree, "getMetadata");
        if (metaObj instanceof Map<?, ?> meta) {
            for (String key : List.of("mod_id", "modId", "modid")) {
                Object val = meta.get(key);
                if (val instanceof String s && !s.isBlank()) {
                    String found = modLookup.get(s.toLowerCase(Locale.ROOT));
                    if (found != null) return found;
                }
            }
        }

        String candidate = stripExtension(treeId).toLowerCase(Locale.ROOT);
        if (modLookup.containsKey(candidate)) return modLookup.get(candidate);

        String stripped = candidate
            .replaceFirst("[-_]config$", "")
            .replaceFirst("[-_]settings$", "");
        if (modLookup.containsKey(stripped)) return modLookup.get(stripped);
        if (modLookup.containsKey(normalizeKey(stripped))) return modLookup.get(normalizeKey(stripped));

        String title = extractNodeText(Reflect.invoke(tree, "getTitle"));
        if (!title.isBlank()) {
            String byTitle = modLookup.get(normalizeKey(title));
            if (byTitle != null) return byTitle;
        }
        return null;
    }

    private static String stripExtension(String id) {
        if (id == null) return "";
        int slash = Math.max(id.lastIndexOf('/'), id.lastIndexOf('\\'));
        String base = slash >= 0 ? id.substring(slash + 1) : id;
        int dot = base.lastIndexOf('.');
        return dot > 0 ? base.substring(0, dot) : base;
    }

    private static String normalizeKey(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static String extractNodeText(Object raw) {
        if (raw == null) return "";
        return Reflect.extractText(raw);
    }

    private static String stringOrEmpty(Object raw) {
        return raw == null ? "" : String.valueOf(raw);
    }

    private static List<String> extractStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof String[] arr) {
            for (String s : arr) {
                if (s != null) out.add(Reflect.stripFormatting(s));
            }
        } else if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null) out.add(Reflect.extractText(item));
            }
        }
        return out;
    }

    private static double toDouble(Object val, double fallback) {
        return val instanceof Number n ? n.doubleValue() : fallback;
    }
}
