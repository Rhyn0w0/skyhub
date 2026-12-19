package dev.skyhub.adapter.mod;

import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.Reflect;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.awt.Color;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Tier-2 Mod-Specific Adapter for Dungeons Guide (v5.x / Fabric 26.2).
 * Indexes FeatureRegistry features, parameters, and AbstractHUDFeature overlays
 * whether Dungeons Guide is installed directly or chain-loaded via dungeonsguide_loader.
 */
public final class DungeonsGuideAdapter implements ModAdapter {
    private static final String MOD_ID = "dungeonsguide";
    private static final String LOADER_MOD_ID = "dungeonsguide_loader";
    private static final String FEATURE_REGISTRY_CLASS = "kr.syeyoung.dungeonsguide.mod.features.FeatureRegistry";
    private static final String CONFIG_CLASS = "kr.syeyoung.dungeonsguide.mod.config.Config";
    private static final String HUD_FEATURE_CLASS = "kr.syeyoung.dungeonsguide.mod.features.AbstractHUDFeature";
    private static final String CONFIG_SCREEN_CLASS = "kr.syeyoung.dungeonsguide.mod.config.guiconfig.configv3.ConfigGuiScreenAdapter";
    private static final String ACOLOR_CLASS = "kr.syeyoung.dungeonsguide.mod.config.types.AColor";
    private static final String GUI_POSITION_CLASS = "kr.syeyoung.dungeonsguide.mod.config.types.GUIPosition";
    private static final String RECT_CLASS = "kr.syeyoung.dungeonsguide.mod.gui.primitive.Rect";
    private static final String SIZE_CLASS = "kr.syeyoung.dungeonsguide.mod.gui.primitive.Size";

    @Override
    public String name() {
        return "Dungeons Guide";
    }

    @Override
    public int priority() {
        return 22;
    }

    @Override
    public void collect(AdapterContext ctx) {
        Class<?> registryClass = Reflect.findClass(FEATURE_REGISTRY_CLASS);
        if (!ctx.isModLoaded(MOD_ID) && !ctx.isModLoaded(LOADER_MOD_ID) && registryClass == null) {
            return;
        }
        if (registryClass == null) {
            return;
        }

        try {
            Object featuresObj = Reflect.invokeStatic(registryClass, "getFeatureList");
            if (!(featuresObj instanceof List<?> features) || features.isEmpty()) {
                return;
            }

            ModEntry mod = ctx.getOrCreateMod(MOD_ID);
            registerNativeMenu(ctx);

            Class<?> configClass = Reflect.findClass(CONFIG_CLASS);
            Runnable saveHook = () -> {
                if (configClass != null) {
                    Reflect.invokeStatic(configClass, "scheduleConfigSave");
                }
            };

            Class<?> hudFeatureClass = Reflect.findClass(HUD_FEATURE_CLASS);
            int settingsAdded = 0;
            int hudsAdded = 0;

            for (Object feature : features) {
                if (feature == null) continue;
                if (!Boolean.TRUE.equals(Reflect.invoke(feature, "shouldShowOnConfig"))) continue;

                settingsAdded += collectFeature(ctx, mod, feature, saveHook);

                if (hudFeatureClass != null && hudFeatureClass.isInstance(feature)) {
                    if (collectHud(ctx, mod, feature, saveHook)) {
                        hudsAdded++;
                    }
                }
            }

            if (settingsAdded > 0 || hudsAdded > 0) {
                ctx.markHealthy(MOD_ID, name(), settingsAdded + " settings, " + hudsAdded + " HUDs");
            }
        } catch (Throwable t) {
            ctx.reportFailure(MOD_ID, name(), t);
        }
    }

    private void registerNativeMenu(AdapterContext ctx) {
        Class<?> screenClass = Reflect.findClass(CONFIG_SCREEN_CLASS);
        if (screenClass == null) return;
        try {
            Constructor<?> ctor = screenClass.getConstructor(Screen.class);
            ctx.registerNativeMenu(MOD_ID, parent -> {
                try {
                    Object screen = ctor.newInstance(parent);
                    return screen instanceof Screen s ? s : null;
                } catch (Throwable ignored) {
                    return null;
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private int collectFeature(AdapterContext ctx, ModEntry mod, Object feature, Runnable saveHook) {
        String key = Reflect.extractText(Reflect.invoke(feature, "getKey"));
        if (key.isBlank()) key = feature.getClass().getSimpleName();

        String featureName = Reflect.extractText(Reflect.invoke(feature, "getName"));
        if (featureName.isBlank()) featureName = SettingEntry.formatIdentifier(key);

        String featureDesc = Reflect.extractText(Reflect.invoke(feature, "getDescription"));
        String rawCategory = Reflect.extractText(Reflect.invoke(feature, "getCategory"));
        String[] catParts = splitCategory(rawCategory);
        String category = catParts[0];
        String baseSubcategory = catParts[1];

        int added = 0;

        if (Boolean.TRUE.equals(Reflect.invoke(feature, "isDisableable"))) {
            ctx.addSetting(SettingEntry.builder()
                .id(MOD_ID + ":feat:" + key)
                .modId(MOD_ID)
                .modName(mod.displayName())
                .category(category)
                .subcategory(baseSubcategory)
                .name(featureName)
                .description(featureDesc)
                .searchTags(List.of("dungeonsguide", "dg", key, featureName))
                .type(SettingType.BOOLEAN)
                .access(new SettingAccess() {
                    @Override public Object get() { return Reflect.invoke(feature, "isEnabled"); }
                    @Override public boolean set(Object v) {
                        Reflect.invoke(feature, "setEnabled", Boolean.TRUE.equals(v));
                        return true;
                    }
                    @Override public void save() { saveHook.run(); }
                })
                .build());
            added++;
        }

        Object paramsObj = Reflect.invoke(feature, "getParameters");
        if (paramsObj instanceof List<?> params) {
            String paramSubcategory = buildParamSubcategory(baseSubcategory, featureName);
            for (Object param : params) {
                if (param == null) continue;
                if (collectParameter(ctx, mod, key, featureName, category, paramSubcategory, param, saveHook)) {
                    added++;
                }
            }
        }

        return added;
    }

    private boolean collectParameter(
        AdapterContext ctx,
        ModEntry mod,
        String featureKey,
        String featureName,
        String category,
        String subcategory,
        Object param,
        Runnable saveHook
    ) {
        Object handler = Reflect.invoke(param, "getFeatureTypeHandler");
        if (handler == null) return false;

        String handlerName = handler.getClass().getSimpleName();
        String paramKey = Reflect.extractText(Reflect.invoke(param, "getKey"));
        if (paramKey.isBlank()) return false;

        String paramName = Reflect.extractText(Reflect.invoke(param, "getName"));
        if (paramName.isBlank()) paramName = SettingEntry.formatIdentifier(paramKey);

        String paramDesc = Reflect.extractText(Reflect.invoke(param, "getDescription"));
        String settingId = MOD_ID + ":param:" + featureKey + ":" + paramKey;
        List<String> tags = List.of("dungeonsguide", "dg", featureKey, paramKey, featureName);

        return switch (handlerName) {
            case "TCBoolean" -> {
                ctx.addSetting(SettingEntry.builder()
                    .id(settingId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .category(category)
                    .subcategory(subcategory)
                    .name(paramName)
                    .description(paramDesc)
                    .searchTags(tags)
                    .type(SettingType.BOOLEAN)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(param, "getValue"); }
                        @Override public boolean set(Object v) {
                            Reflect.invoke(param, "setValue", Boolean.TRUE.equals(v));
                            return true;
                        }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "TCInteger" -> {
                ctx.addSetting(SettingEntry.builder()
                    .id(settingId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .category(category)
                    .subcategory(subcategory)
                    .name(paramName)
                    .description(paramDesc)
                    .searchTags(tags)
                    .type(SettingType.INT)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(param, "getValue"); }
                        @Override public boolean set(Object v) {
                            if (!(v instanceof Number n)) return false;
                            Reflect.invoke(param, "setValue", n.intValue());
                            return true;
                        }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "TCDouble" -> {
                ctx.addSetting(SettingEntry.builder()
                    .id(settingId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .category(category)
                    .subcategory(subcategory)
                    .name(paramName)
                    .description(paramDesc)
                    .searchTags(tags)
                    .type(SettingType.DOUBLE)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(param, "getValue"); }
                        @Override public boolean set(Object v) {
                            if (!(v instanceof Number n)) return false;
                            Reflect.invoke(param, "setValue", n.doubleValue());
                            return true;
                        }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "TCString" -> {
                ctx.addSetting(SettingEntry.builder()
                    .id(settingId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .category(category)
                    .subcategory(subcategory)
                    .name(paramName)
                    .description(paramDesc)
                    .searchTags(tags)
                    .type(SettingType.STRING)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(param, "getValue"); }
                        @Override public boolean set(Object v) {
                            Reflect.invoke(param, "setValue", v == null ? "" : String.valueOf(v));
                            return true;
                        }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "TCEnum" -> {
                Object valsObj = Reflect.invoke(handler, "getValues");
                if (!(valsObj instanceof Object[] enumVals) || enumVals.length == 0) yield false;
                List<String> labels = new ArrayList<>(enumVals.length);
                List<Object> values = new ArrayList<>(enumVals.length);
                for (Object ev : enumVals) {
                    if (ev == null) continue;
                    labels.add(formatEnumLabel(ev));
                    values.add(ev);
                }
                if (values.isEmpty()) yield false;
                ctx.addSetting(SettingEntry.builder()
                    .id(settingId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .category(category)
                    .subcategory(subcategory)
                    .name(paramName)
                    .description(paramDesc)
                    .searchTags(tags)
                    .type(SettingType.ENUM)
                    .enumOptions(labels, values)
                    .access(new SettingAccess() {
                        @Override public Object get() { return Reflect.invoke(param, "getValue"); }
                        @Override public boolean set(Object v) {
                            if (v == null) return false;
                            Reflect.invoke(param, "setValue", v);
                            return true;
                        }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "TCAColor" -> {
                ctx.addSetting(SettingEntry.builder()
                    .id(settingId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .category(category)
                    .subcategory(subcategory)
                    .name(paramName)
                    .description(paramDesc)
                    .searchTags(tags)
                    .type(SettingType.COLOR)
                    .access(new SettingAccess() {
                        @Override public Object get() {
                            Object cur = Reflect.invoke(param, "getValue");
                            return cur instanceof Color c ? c.getRGB() : 0xFFFFFFFF;
                        }
                        @Override public boolean set(Object v) {
                            if (!(v instanceof Number n)) return false;
                            Object aColor = createAColor(n.intValue(), Reflect.invoke(param, "getValue"));
                            if (aColor == null) return false;
                            Reflect.invoke(param, "setValue", aColor);
                            return true;
                        }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            case "TCOptAColor" -> {
                ctx.addSetting(SettingEntry.builder()
                    .id(settingId)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .category(category)
                    .subcategory(subcategory)
                    .name(paramName)
                    .description(paramDesc)
                    .searchTags(tags)
                    .type(SettingType.COLOR)
                    .access(new SettingAccess() {
                        @Override public Object get() {
                            Object cur = Reflect.invoke(param, "getValue");
                            if (cur instanceof Optional<?> opt && opt.isPresent() && opt.get() instanceof Color c) {
                                return c.getRGB();
                            }
                            return 0x00000000;
                        }
                        @Override public boolean set(Object v) {
                            if (!(v instanceof Number n)) return false;
                            Object prev = null;
                            Object cur = Reflect.invoke(param, "getValue");
                            if (cur instanceof Optional<?> opt && opt.isPresent()) {
                                prev = opt.get();
                            }
                            Object aColor = createAColor(n.intValue(), prev);
                            if (aColor == null) return false;
                            Reflect.invoke(param, "setValue", Optional.of(aColor));
                            return true;
                        }
                        @Override public void save() { saveHook.run(); }
                    })
                    .build());
                yield true;
            }
            default -> false;
        };
    }

    private boolean collectHud(AdapterContext ctx, ModEntry mod, Object hudFeature, Runnable saveHook) {
        if (Reflect.invoke(hudFeature, "getFeatureRect") == null) return false;

        String key = Reflect.extractText(Reflect.invoke(hudFeature, "getKey"));
        if (key.isBlank()) key = hudFeature.getClass().getSimpleName();

        String name = Reflect.extractText(Reflect.invoke(hudFeature, "getName"));
        if (name.isBlank()) name = SettingEntry.formatIdentifier(key);

        String rawCategory = Reflect.extractText(Reflect.invoke(hudFeature, "getCategory"));
        String category = splitCategory(rawCategory)[0];
        boolean disableable = Boolean.TRUE.equals(Reflect.invoke(hudFeature, "isDisableable"));

        HudWidget.Builder builder = HudWidget.builder()
            .id(MOD_ID + ":hud:" + key)
            .modId(MOD_ID)
            .modName(mod.displayName())
            .name(name)
            .category(category)
            .enabled(
                () -> Boolean.TRUE.equals(Reflect.invoke(hudFeature, "isEnabled")),
                disableable ? enabled -> Reflect.invoke(hudFeature, "setEnabled", enabled) : null
            )
            .position(
                () -> readHudCoord(hudFeature, true),
                () -> readHudCoord(hudFeature, false),
                x -> writeHudPosition(hudFeature, x, readHudCoord(hudFeature, false)),
                y -> writeHudPosition(hudFeature, readHudCoord(hudFeature, true), y)
            )
            .size(
                () -> readHudDimension(hudFeature, true),
                () -> readHudDimension(hudFeature, false)
            )
            .saveHook(saveHook);

        Object scaleParam = Reflect.invoke(hudFeature, "getParameter", "scale");
        if (scaleParam != null) {
            Object handler = Reflect.invoke(scaleParam, "getFeatureTypeHandler");
            if (handler != null && "TCDouble".equals(handler.getClass().getSimpleName())) {
                builder.scale(
                    () -> toDouble(Reflect.invoke(scaleParam, "getValue"), 1.0),
                    s -> Reflect.invoke(scaleParam, "setValue", s)
                );
            }
        }

        ctx.addHudWidget(builder.build());
        return true;
    }

    private static int readHudDimension(Object hudFeature, boolean width) {
        Object pos = Reflect.invoke(hudFeature, "getFeatureRect");
        if (pos != null) {
            Object dim = Reflect.invoke(pos, width ? "getWidth" : "getHeight");
            if (dim instanceof Number n && n.doubleValue() > 0) {
                return Math.max(width ? 40 : 16, (int) Math.round(n.doubleValue()));
            }
        }
        double min = toDouble(Reflect.invoke(hudFeature, width ? "minWidth" : "minHeight"), width ? 100.0 : 22.0);
        return Math.max(width ? 90 : 20, (int) Math.round(min));
    }

    private static int readHudCoord(Object hudFeature, boolean horizontal) {
        Object pos = Reflect.invoke(hudFeature, "getFeatureRect");
        if (pos == null) return 10;

        double[] screen = guiScreenDimensions();
        int w = readHudDimension(hudFeature, true);
        int h = readHudDimension(hudFeature, false);
        Object size = newSize(w, h);
        if (size == null) return 10;

        Object rect = Reflect.invoke(pos, "position", screen[0], screen[1], size);
        if (rect == null) return 10;
        return (int) Math.round(toDouble(Reflect.invoke(rect, horizontal ? "getX" : "getY"), 10.0));
    }

    private static void writeHudPosition(Object hudFeature, int x, int y) {
        Object prevPos = Reflect.invoke(hudFeature, "getFeatureRect");
        Class<?> guiPosClass = Reflect.findClass(GUI_POSITION_CLASS);
        if (guiPosClass == null) return;

        double[] screen = guiScreenDimensions();
        int w = readHudDimension(hudFeature, true);
        int h = readHudDimension(hudFeature, false);
        Object rect = newRect(x, y, w, h);
        if (rect == null) return;

        Object newPos = Reflect.invokeStatic(guiPosClass, "of", rect, screen[0], screen[1]);
        if (newPos == null) return;

        if (prevPos != null) {
            Object prevW = Reflect.invoke(prevPos, "getWidth");
            Object prevH = Reflect.invoke(prevPos, "getHeight");
            if (prevW instanceof Double) Reflect.invoke(newPos, "setWidth", prevW);
            if (prevH instanceof Double) Reflect.invoke(newPos, "setHeight", prevH);
        }

        Reflect.invoke(hudFeature, "setFeatureRect", newPos);
    }

    private static double[] guiScreenDimensions() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getWindow() != null) {
                int w = mc.getWindow().getGuiScaledWidth();
                int h = mc.getWindow().getGuiScaledHeight();
                if (w > 0 && h > 0) {
                    return new double[]{w, h};
                }
            }
        } catch (Throwable ignored) {
        }
        return new double[]{427.0, 240.0};
    }

    private static Object newSize(double w, double h) {
        Class<?> sizeClass = Reflect.findClass(SIZE_CLASS);
        if (sizeClass == null) return null;
        try {
            return sizeClass.getConstructor(double.class, double.class).newInstance(w, h);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object newRect(double x, double y, double w, double h) {
        Class<?> rectClass = Reflect.findClass(RECT_CLASS);
        if (rectClass == null) return null;
        try {
            return rectClass.getConstructor(double.class, double.class, double.class, double.class).newInstance(x, y, w, h);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object createAColor(int argb, Object previous) {
        Class<?> aColorClass = Reflect.findClass(ACOLOR_CLASS);
        if (aColorClass == null) return null;
        try {
            Object color = aColorClass.getConstructor(int.class, boolean.class).newInstance(argb, true);
            if (previous != null && aColorClass.isInstance(previous)) {
                Object chroma = Reflect.invoke(previous, "isChroma");
                Object speed = Reflect.invoke(previous, "getChromaSpeed");
                if (chroma instanceof Boolean b) Reflect.invoke(color, "setChroma", b);
                if (speed instanceof Float f) Reflect.invoke(color, "setChromaSpeed", f);
            }
            return color;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String[] splitCategory(String rawCategory) {
        if (rawCategory == null || rawCategory.isBlank()) {
            return new String[]{"General", ""};
        }
        int dot = rawCategory.indexOf('.');
        if (dot < 0) {
            return new String[]{rawCategory.trim(), ""};
        }
        String cat = rawCategory.substring(0, dot).trim();
        String sub = rawCategory.substring(dot + 1).replace(".", " / ").trim();
        return new String[]{cat.isEmpty() ? "General" : cat, sub};
    }

    static String buildParamSubcategory(String baseSubcategory, String featureName) {
        if (baseSubcategory == null || baseSubcategory.isBlank()) {
            return featureName;
        }
        if (featureName == null || featureName.isBlank() || baseSubcategory.equalsIgnoreCase(featureName)) {
            return baseSubcategory;
        }
        return baseSubcategory + " / " + featureName;
    }

    private static String formatEnumLabel(Object ev) {
        String raw = Reflect.stripFormatting(String.valueOf(ev));
        if (ev instanceof Enum<?> e && raw.equals(e.name())) {
            return SettingEntry.formatIdentifier(raw);
        }
        return raw.isBlank() ? SettingEntry.formatIdentifier(String.valueOf(ev)) : raw;
    }

    private static double toDouble(Object o, double fallback) {
        return o instanceof Number n ? n.doubleValue() : fallback;
    }
}
