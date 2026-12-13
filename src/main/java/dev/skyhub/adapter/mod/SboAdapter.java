package dev.skyhub.adapter.mod;

import dev.skyhub.adapter.AdapterContext;
import dev.skyhub.adapter.ModAdapter;
import dev.skyhub.model.ModEntry;
import dev.skyhub.model.SettingAccess;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.model.SettingType;
import dev.skyhub.util.Reflect;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Tier-2 Mod-Specific Adapter for SBO (Skyblock Overhaul, v0.8.1+ on MC 26.2).
 * Walks net.sbo.mod.settings.Settings.INSTANCE recursively and saves directly via Settings.save().
 */
public final class SboAdapter implements ModAdapter {
    private static final String MOD_ID = "sbo";
    private static final String SETTINGS_CLASS = "net.sbo.mod.settings.Settings";

    @Override
    public String name() {
        return "SBO";
    }

    @Override
    public int priority() {
        return 30;
    }

    @Override
    public void collect(AdapterContext ctx) {
        if (!ctx.isModLoaded(MOD_ID)) return;

        Class<?> settingsClass = Reflect.findClass(SETTINGS_CLASS);
        if (settingsClass == null) return;

        try {
            Object root = Reflect.getStaticField(settingsClass, "INSTANCE");
            if (root == null) return;

            ModEntry mod = ctx.getOrCreateMod(MOD_ID);
            Runnable saveHook = () -> saveConfig(root);

            int added = collectCategory(ctx, mod, root, "", "", saveHook, 0);
            if (added > 0) {
                ctx.markHealthy(MOD_ID, name(), added + " settings indexed via SBO");
            }
        } catch (Throwable t) {
            ctx.reportFailure(MOD_ID, name(), t);
        }
    }

    /**
     * Persists SBO's root config across versions:
     * - SBO 0.8.1-beta.1–beta.4 exposed a 0-arg save()
     * - SBO 0.8.1-beta.9+ changed save() to save(autosave: Boolean = true)
     */
    static void saveConfig(Object root) {
        if (root == null) return;
        if (Reflect.findMethod(root.getClass(), "save") != null) {
            Reflect.invoke(root, "save");
        } else {
            Reflect.invoke(root, "save", true);
        }
    }

    private int collectCategory(
        AdapterContext ctx,
        ModEntry mod,
        Object category,
        String categoryPath,
        String subcategoryPath,
        Runnable saveHook,
        int depth
    ) {
        if (category == null || depth > 6) return 0;
        int added = 0;

        Object entriesObj = Reflect.invoke(category, "getEntries");
        if (entriesObj instanceof List<?> entries) {
            for (Object entry : entries) {
                if (entry == null) continue;
                try {
                    if (collectEntry(ctx, mod, categoryPath, subcategoryPath, entry, saveHook)) {
                        added++;
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        Object childrenObj = Reflect.invoke(category, "getChildren");
        if (childrenObj instanceof Collection<?> children) {
            for (Object child : children) {
                if (child == null) continue;
                String childName = Reflect.stripFormatting(String.valueOf(Reflect.invoke(child, "getName")));
                if (childName.isBlank()) {
                    childName = SettingEntry.formatIdentifier(String.valueOf(Reflect.invoke(child, "getId")));
                }
                String nextCat = categoryPath.isEmpty() ? childName : categoryPath;
                String nextSub = categoryPath.isEmpty() ? "" : (subcategoryPath.isEmpty() ? childName : subcategoryPath + " \u203A " + childName);
                added += collectCategory(ctx, mod, child, nextCat, nextSub, saveHook, depth + 1);
            }
        }

        return added;
    }

    boolean collectEntry(
        AdapterContext ctx,
        ModEntry mod,
        String category,
        String subcategory,
        Object entry,
        Runnable saveHook
    ) {
        String simple = entry.getClass().getSimpleName();
        String id = Reflect.extractText(Reflect.invoke(entry, "getId"));
        String name = Reflect.extractText(Reflect.invoke(entry, "getName"));
        String desc = Reflect.extractText(Reflect.invoke(entry, "getDescription"));
        if (name.isBlank()) name = SettingEntry.formatIdentifier(id);

        // Read optional Sub header cleanly via field to avoid Kotlin internal name mangling across versions
        String fullSub = subcategory;
        Object subObj = Reflect.getField(entry, "sub");
        if (subObj != null) {
            Object subNameObj = Reflect.invoke(subObj, "getTitle");
            if (!(subNameObj instanceof String sn) || sn.isBlank()) {
                subNameObj = Reflect.invoke(subObj, "getName");
            }
            if (subNameObj instanceof String sn && !sn.isBlank()) {
                String cleanSub = Reflect.stripFormatting(sn);
                fullSub = fullSub.isEmpty() ? cleanSub : (fullSub + " \u203A " + cleanSub);
            }
        }

        String resolvedCat = category.isEmpty() ? "General" : category;
        String uniqueId = MOD_ID + ":cfg:" + resolvedCat + ":" + fullSub + ":" + id;

        return switch (simple) {
            case "BooleanEntry" -> {
                ctx.addSetting(SettingEntry.builder()
                    .id(uniqueId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .modAccentColor(mod.accentColor())
                    .category(resolvedCat)
                    .subcategory(fullSub)
                    .name(name)
                    .description(desc)
                    .searchTags(List.of("sbo", id))
                    .type(SettingType.BOOLEAN)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(entry, "getValue"); }
                        @Override public boolean set(Object v) {
                            Reflect.invoke(entry, "set", Boolean.TRUE.equals(v));
                            return true;
                        }
                        @Override public Object defaultValue() { return Reflect.invoke(entry, "getDefault"); }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "NumberEntry" -> {
                Object val = Reflect.invoke(entry, "getValue");
                boolean isInt = val instanceof Integer || val instanceof Long;
                double min = 0.0;
                double max = 100.0;
                Object rangeObj = Reflect.invoke(entry, "getRange");
                if (rangeObj != null) {
                    Object start = Reflect.invoke(rangeObj, "getStart");
                    Object end = Reflect.invoke(rangeObj, "getEndInclusive");
                    if (start instanceof Number n) min = n.doubleValue();
                    if (end instanceof Number n) max = n.doubleValue();
                }
                if (max <= min) max = min + 100.0;
                double step = isInt ? 1.0 : Math.max(0.05, (max - min) / 100.0);

                ctx.addSetting(SettingEntry.builder()
                    .id(uniqueId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .modAccentColor(mod.accentColor())
                    .category(resolvedCat)
                    .subcategory(fullSub)
                    .name(name)
                    .description(desc)
                    .searchTags(List.of("sbo", id))
                    .type(isInt ? SettingType.INT : SettingType.DOUBLE)
                    .range(min, max, step)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(entry, "getValue"); }
                        @Override public boolean set(Object v) {
                            if (!(v instanceof Number n)) return false;
                            Object cur = Reflect.invoke(entry, "getValue");
                            Number coerced = cur instanceof Integer ? n.intValue()
                                : cur instanceof Float ? n.floatValue()
                                : cur instanceof Long ? n.longValue()
                                : n.doubleValue();
                            Reflect.invoke(entry, "set", coerced);
                            return true;
                        }
                        @Override public Object defaultValue() { return Reflect.invoke(entry, "getDefault"); }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "StringEntry" -> {
                ctx.addSetting(SettingEntry.builder()
                    .id(uniqueId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .modAccentColor(mod.accentColor())
                    .category(resolvedCat)
                    .subcategory(fullSub)
                    .name(name)
                    .description(desc)
                    .searchTags(List.of("sbo", id))
                    .type(SettingType.STRING)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(entry, "getValue"); }
                        @Override public boolean set(Object v) {
                            Reflect.invoke(entry, "set", String.valueOf(v));
                            return true;
                        }
                        @Override public Object defaultValue() { return Reflect.invoke(entry, "getDefault"); }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "ChoiceEntry" -> {
                Object fn = Reflect.invoke(entry, "getOptions");
                Object choicesObj = fn != null ? Reflect.invoke(fn, "invoke") : null;
                if (!(choicesObj instanceof List<?> choices) || choices.isEmpty()) yield false;

                List<String> labels = new ArrayList<>(choices.size());
                List<Object> values = new ArrayList<>(choices.size());
                for (Object c : choices) {
                    if (c == null) continue;
                    Object cid = Reflect.invoke(c, "getId");
                    Object clabel = Reflect.invoke(c, "getLabel");
                    if (cid == null) continue;
                    values.add(String.valueOf(cid));
                    String lbl = clabel instanceof String s && !s.isBlank()
                        ? Reflect.stripFormatting(s)
                        : SettingEntry.formatIdentifier(String.valueOf(cid));
                    labels.add(lbl);
                }
                if (values.isEmpty()) yield false;

                ctx.addSetting(SettingEntry.builder()
                    .id(uniqueId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .modAccentColor(mod.accentColor())
                    .category(resolvedCat)
                    .subcategory(fullSub)
                    .name(name)
                    .description(desc)
                    .searchTags(List.of("sbo", id))
                    .type(SettingType.ENUM)
                    .enumOptions(labels, values)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(entry, "getValue"); }
                        @Override public boolean set(Object v) {
                            Reflect.invoke(entry, "set", String.valueOf(v));
                            return true;
                        }
                        @Override public Object defaultValue() { return Reflect.invoke(entry, "getDefault"); }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "OptionEntry" -> {
                Object constantsObj = Reflect.invoke(entry, "getConstants");
                if (!(constantsObj instanceof List<?> constants) || constants.isEmpty()) yield false;

                List<String> labels = new ArrayList<>(constants.size());
                List<Object> values = new ArrayList<>(constants.size());
                for (Object c : constants) {
                    if (c == null) continue;
                    values.add(c);
                    Object labelObj = Reflect.invoke(c, "getLabel");
                    String lbl = labelObj instanceof String s && !s.isBlank()
                        ? Reflect.stripFormatting(s)
                        : SettingEntry.formatIdentifier(c instanceof Enum<?> e ? e.name() : c.toString());
                    labels.add(lbl);
                }
                if (values.isEmpty()) yield false;

                ctx.addSetting(SettingEntry.builder()
                    .id(uniqueId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .modAccentColor(mod.accentColor())
                    .category(resolvedCat)
                    .subcategory(fullSub)
                    .name(name)
                    .description(desc)
                    .searchTags(List.of("sbo", id))
                    .type(SettingType.ENUM)
                    .enumOptions(labels, values)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(entry, "getValue"); }
                        @Override public boolean set(Object v) {
                            Reflect.invoke(entry, "set", v);
                            return true;
                        }
                        @Override public Object defaultValue() { return Reflect.invoke(entry, "getDefault"); }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "ColorEntry" -> {
                ctx.addSetting(SettingEntry.builder()
                    .id(uniqueId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .modAccentColor(mod.accentColor())
                    .category(resolvedCat)
                    .subcategory(fullSub)
                    .name(name)
                    .description(desc)
                    .searchTags(List.of("sbo", id))
                    .type(SettingType.COLOR)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(entry, "getValue"); }
                        @Override public boolean set(Object v) {
                            if (v instanceof Number n) {
                                Reflect.invoke(entry, "set", n.intValue());
                                return true;
                            }
                            return false;
                        }
                        @Override public Object defaultValue() { return Reflect.invoke(entry, "getDefault"); }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            default -> false;
        };
    }
}
