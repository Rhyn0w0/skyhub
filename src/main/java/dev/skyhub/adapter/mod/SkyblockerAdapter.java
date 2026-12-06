package dev.skyhub.adapter.mod;

import com.google.gson.JsonObject;
import dev.skyhub.adapter.AdapterContext;
import dev.skyhub.adapter.ModAdapter;
import dev.skyhub.adapter.framework.DandelionConfigCollector;
import dev.skyhub.model.HudWidget;
import dev.skyhub.model.ModEntry;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.util.Reflect;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.lang.reflect.Constructor;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Tier-2 Mod-Specific Adapter for Skyblocker (v6.11.0–6.12.0+ on MC 26.2).
 * Indexes all Dandelion config categories via DandelionConfigCollector and
 * all Skyblocker HUD widgets from WidgetManager.WIDGET_INSTANCES.
 */
public final class SkyblockerAdapter implements ModAdapter {
    private static final String MOD_ID = "skyblocker";
    private static final String CONFIG_MANAGER_CLASS = "de.hysky.skyblocker.config.SkyblockerConfigManager";
    private static final String WIDGET_MANAGER_CLASS = "de.hysky.skyblocker.skyblock.tabhud.screenbuilder.WidgetManager";
    private static final String WIDGET_CONFIG_SCREEN_CLASS = "de.hysky.skyblocker.skyblock.tabhud.config.WidgetsConfigurationScreen";
    private static final String POSITION_RULE_CLASS = "de.hysky.skyblocker.skyblock.tabhud.screenbuilder.pipeline.PositionRule";
    private static final String POSITION_POINT_CLASS = "de.hysky.skyblocker.skyblock.tabhud.screenbuilder.pipeline.PositionRule$Point";
    private static final String WIDGET_CONFIG_CLASS = "de.hysky.skyblocker.skyblock.tabhud.screenbuilder.WidgetConfig";

    private static final List<String> CATEGORY_CLASSES = List.of(
        "de.hysky.skyblocker.config.categories.GeneralCategory",
        "de.hysky.skyblocker.config.categories.UIAndVisualsCategory",
        "de.hysky.skyblocker.config.categories.HelperCategory",
        "de.hysky.skyblocker.config.categories.DungeonsCategory",
        "de.hysky.skyblocker.config.categories.ForagingCategory",
        "de.hysky.skyblocker.config.categories.CrimsonIsleCategory",
        "de.hysky.skyblocker.config.categories.MiningCategory",
        "de.hysky.skyblocker.config.categories.FarmingCategory",
        "de.hysky.skyblocker.config.categories.HuntingCategory",
        "de.hysky.skyblocker.config.categories.OtherLocationsCategory",
        "de.hysky.skyblocker.config.categories.SlayersCategory",
        "de.hysky.skyblocker.config.categories.ChatCategory",
        "de.hysky.skyblocker.config.categories.QuickNavigationCategory",
        "de.hysky.skyblocker.config.categories.EventNotificationsCategory",
        "de.hysky.skyblocker.config.categories.MiscCategory",
        "de.hysky.skyblocker.config.categories.DebugCategory"
    );

    @Override
    public String name() {
        return "Skyblocker (Dandelion)";
    }

    @Override
    public int priority() {
        return 15;
    }

    @Override
    public void collect(AdapterContext ctx) {
        if (!ctx.isModLoaded(MOD_ID)) return;

        Class<?> mgrClass = Reflect.findClass(CONFIG_MANAGER_CLASS);
        if (mgrClass == null) return;

        try {
            ModEntry mod = ctx.getOrCreateMod(MOD_ID);

            // 1. Native Skyblocker config & HUD openers
            ctx.registerNativeMenu(MOD_ID, parent -> {
                Object s = Reflect.invokeStatic(mgrClass, "createGUI", parent);
                return s instanceof Screen screen ? screen : null;
            });
            Class<?> widgetScreenClass = Reflect.findClass(WIDGET_CONFIG_SCREEN_CLASS);
            if (widgetScreenClass != null) {
                ctx.registerNativeHud(MOD_ID, () -> {
                    try {
                        Object screen = widgetScreenClass.getDeclaredConstructor().newInstance();
                        if (screen instanceof Screen s) {
                            Minecraft.getInstance().gui.setScreen(s);
                        }
                    } catch (Throwable ignored) {
                    }
                });
            }

            // 2. Index all Dandelion categories against the live SkyblockerConfig
            Object dandelionMgr = Reflect.getStaticField(mgrClass, "CONFIG_MANAGER");
            Object defaults = dandelionMgr != null ? Reflect.invoke(dandelionMgr, "defaults") : null;
            Object liveConfig = Reflect.invokeStatic(mgrClass, "get");

            Runnable saveHook = () -> {
                if (dandelionMgr != null) {
                    Reflect.invoke(dandelionMgr, "save");
                    Reflect.invoke(dandelionMgr, "updatePatchedInstance");
                }
            };

            int settingsAdded = 0;
            if (defaults != null && liveConfig != null) {
                for (String catClassName : CATEGORY_CLASSES) {
                    Class<?> catClass = Reflect.findClass(catClassName);
                    if (catClass == null) continue;
                    try {
                        Object category = Reflect.invokeStatic(catClass, "create", defaults, liveConfig);
                        if (category != null) {
                            settingsAdded += DandelionConfigCollector.collectCategory(ctx, mod, category, saveHook);
                        }
                    } catch (Throwable ignored) {
                        // Single category change won't break the rest of Skyblocker
                    }
                }
            }

            // 3. Index Skyblocker HUD widgets from WidgetManager.WIDGET_INSTANCES
            int hudsAdded = collectHudWidgets(ctx, mod);

            if (settingsAdded > 0 || hudsAdded > 0) {
                ctx.markHealthy(MOD_ID, name(), settingsAdded + " settings, " + hudsAdded + " HUD widgets");
            }
        } catch (Throwable t) {
            ctx.reportFailure(MOD_ID, name(), t);
        }
    }

    private int collectHudWidgets(AdapterContext ctx, ModEntry mod) {
        Class<?> wmClass = Reflect.findClass(WIDGET_MANAGER_CLASS);
        if (wmClass == null) return 0;

        Object mapObj = Reflect.getStaticField(wmClass, "WIDGET_INSTANCES");
        if (!(mapObj instanceof Map<?, ?> widgets)) return 0;

        int count = 0;

        for (Map.Entry<?, ?> entry : widgets.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object widget = entry.getValue();
            if (widget == null) continue;

            try {
                String title = extractWidgetTitle(widget, key);
                ctx.addHudWidget(HudWidget.builder()
                    .id(MOD_ID + ":hud:" + key)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .modAccentColor(mod.accentColor())
                    .name(title)
                    .category("HUD Widget")
                    .enabled(() -> Boolean.TRUE.equals(Reflect.invoke(widget, "shouldRender")), null)
                    .position(
                        () -> toInt(Reflect.invoke(widget, "getX"), 10),
                        () -> toInt(Reflect.invoke(widget, "getY"), 10),
                        x -> {
                            Reflect.invoke(widget, "setX", x);
                            int curY = toInt(Reflect.invoke(widget, "getY"), 10);
                            float curScale = (float) toDouble(Reflect.getField(widget, "scale"), 1.0);
                            syncWidgetConfigInMemory(wmClass, widget, key, x, curY, curScale);
                        },
                        y -> {
                            Reflect.invoke(widget, "setY", y);
                            int curX = toInt(Reflect.invoke(widget, "getX"), 10);
                            float curScale = (float) toDouble(Reflect.getField(widget, "scale"), 1.0);
                            syncWidgetConfigInMemory(wmClass, widget, key, curX, y, curScale);
                        }
                    )
                    .size(
                        () -> Math.max(64, readUnscaledDimension(widget, "w", "getWidth", 110)),
                        () -> Math.max(20, readUnscaledDimension(widget, "h", "getHeight", 36))
                    )
                    .scale(
                        () -> toDouble(Reflect.getField(widget, "scale"), 1.0),
                        s -> {
                            float fs = (float) s;
                            Reflect.setField(widget, "scale", fs);
                            int curX = toInt(Reflect.invoke(widget, "getX"), 10);
                            int curY = toInt(Reflect.invoke(widget, "getY"), 10);
                            syncWidgetConfigInMemory(wmClass, widget, key, curX, curY, fs);
                        }
                    )
                    .saveHook(() -> flushAndSaveWidgetManager(wmClass))
                    .build());
                count++;
            } catch (Throwable ignored) {
            }
        }
        return count;
    }

    private int readUnscaledDimension(Object widget, String fieldName, String fallbackGetter, int fallback) {
        Object raw = Reflect.getField(widget, fieldName);
        if (raw instanceof Number n && n.intValue() > 0) {
            return n.intValue();
        }
        return toInt(Reflect.invoke(widget, fallbackGetter), fallback);
    }

    private void syncWidgetConfigInMemory(Class<?> wmClass, Object widget, String key, int x, int y, float scale) {
        Object newRule = createTopLeftPositionRule(x, y);
        Class<?> widgetConfigClass = Reflect.findClass(WIDGET_CONFIG_CLASS);
        syncWidgetConfigInMemory(wmClass, widget, key, scale, newRule, widgetConfigClass);
    }

    static void syncWidgetConfigInMemory(
        Class<?> wmClass,
        Object widget,
        String key,
        float scale,
        Object newRule,
        Class<?> widgetConfigClass
    ) {
        if (newRule != null) {
            updateLivePositionedWidgetRule(wmClass, widget, key, newRule);
        }

        Object screenBuilder = Reflect.getStaticField(wmClass, "SCREEN_BUILDER");
        Object hudLayer = screenBuilder != null ? Reflect.invoke(screenBuilder, "hud") : null;
        Object activeLayerConfig = hudLayer != null ? Reflect.getField(hudLayer, "config") : null;

        Set<Object> visitedLayers = Collections.newSetFromMap(new IdentityHashMap<>());
        if (newRule != null && widgetConfigClass != null) {
            if (activeLayerConfig != null && visitedLayers.add(activeLayerConfig)) {
                updateLayerConfigWidget(activeLayerConfig, key, scale, newRule, widgetConfigClass);
            }

            Object cfg = Reflect.getStaticField(wmClass, "CONFIG");
            Object screenConfigsObj = cfg != null ? Reflect.invoke(cfg, "screenConfigs") : null;
            if (screenConfigsObj instanceof Map<?, ?> screenConfigs) {
                for (Object sc : screenConfigs.values()) {
                    if (sc == null) continue;
                    Object layerCfg = Reflect.invoke(sc, "hud");
                    if (layerCfg != null && visitedLayers.add(layerCfg)) {
                        updateLayerConfigWidget(layerCfg, key, scale, newRule, widgetConfigClass);
                    }
                }
            }
        }
    }

    static void flushAndSaveWidgetManager(Class<?> wmClass) {
        Object screenBuilder = Reflect.getStaticField(wmClass, "SCREEN_BUILDER");
        Object hudLayer = screenBuilder != null ? Reflect.invoke(screenBuilder, "hud") : null;
        if (hudLayer != null) {
            Reflect.invoke(hudLayer, "update");
        }
        Reflect.invokeStatic(wmClass, "saveConfig");
    }

    private static void updateLivePositionedWidgetRule(Class<?> wmClass, Object widget, String key, Object newRule) {
        Object screenBuilder = Reflect.getStaticField(wmClass, "SCREEN_BUILDER");
        if (screenBuilder == null) return;
        Object hudLayer = Reflect.invoke(screenBuilder, "hud");
        if (hudLayer == null) return;

        Object listObj = Reflect.getField(hudLayer, "widgets");
        if (!(listObj instanceof Collection<?> positionedWidgets)) {
            listObj = Reflect.invoke(hudLayer, "getRendered");
        }
        if (!(listObj instanceof Collection<?> positionedWidgets)) return;

        for (Object pw : positionedWidgets) {
            if (pw == null) continue;
            Object pwWidget = Reflect.getField(pw, "widget");
            if (pwWidget == widget || (pwWidget != null && key.equals(Reflect.invoke(pwWidget, "getInternalID")))) {
                Reflect.setField(pw, "rule", newRule);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void updateLayerConfigWidget(
        Object layerConfig,
        String key,
        float scale,
        Object newRule,
        Class<?> widgetConfigClass
    ) {
        Object widgetsObj = Reflect.invoke(layerConfig, "widgets");
        if (!(widgetsObj instanceof Map<?, ?> rawMap)) return;
        Map<Object, Object> widgetsMap = (Map<Object, Object>) rawMap;
        Object existing = widgetsMap.get(key);
        if (existing == null) return;

        Object cfgOptObj = Reflect.invoke(existing, "config");
        if (!(cfgOptObj instanceof Optional<?> cfgOpt) || cfgOpt.isEmpty()) {
            // Preserve disabled widgets (WidgetConfig.disabled() has Optional.empty() config)
            return;
        }

        JsonObject json = (cfgOpt.get() instanceof JsonObject existingJson)
            ? existingJson.deepCopy()
            : new JsonObject();
        json.addProperty("scale", scale);

        Object updated = createWidgetConfig(widgetConfigClass, json, newRule);
        if (updated != null) {
            widgetsMap.put(key, updated);
        }
    }

    private static Object createTopLeftPositionRule(int x, int y) {
        Class<?> ruleClass = Reflect.findClass(POSITION_RULE_CLASS);
        Class<?> pointClass = Reflect.findClass(POSITION_POINT_CLASS);
        if (ruleClass == null || pointClass == null) return null;
        Object defaultPoint = Reflect.getStaticField(pointClass, "DEFAULT");
        if (defaultPoint == null) return null;
        try {
            Constructor<?> ctor = ruleClass.getConstructor(Optional.class, pointClass, pointClass, int.class, int.class);
            return ctor.newInstance(Optional.empty(), defaultPoint, defaultPoint, x, y);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object createWidgetConfig(Class<?> widgetConfigClass, JsonObject json, Object positionRule) {
        try {
            Constructor<?> ctor = widgetConfigClass.getConstructor(Optional.class, Optional.class);
            return ctor.newInstance(Optional.of(json), Optional.of(positionRule));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String extractWidgetTitle(Object widget, String fallback) {
        Object info = Reflect.invoke(widget, "getInformation");
        if (info != null) {
            Object nameObj = Reflect.invoke(info, "name");
            String text = Reflect.extractText(nameObj);
            if (!text.isBlank()) return text;
        }
        return SettingEntry.formatIdentifier(fallback);
    }

    private int toInt(Object obj, int fallback) {
        return obj instanceof Number n ? n.intValue() : fallback;
    }

    private double toDouble(Object obj, double fallback) {
        return obj instanceof Number n ? n.doubleValue() : fallback;
    }
}
