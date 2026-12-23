package dev.skyhub.adapter.mod;

import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.Reflect;

import java.util.Collection;
import java.util.List;

/**
 * Tier-2 Mod-Specific Adapter for Feesh (Fabric 26.2).
 * Extracts Feesh HUD overlays from FeeshGui.registeredGuis, persists coordinates/scales via
 * PersistentDataManager.INSTANCE.updateOverlayCoordsData(...), and registers MoveGuis.INSTANCE.moveAllGuis().
 * (Feesh's ResourcefulConfig settings are indexed by ResourcefulConfigAdapter.)
 */
public final class FeeshAdapter implements ModAdapter {
    private static final String MOD_ID = "feesh";
    private static final String FEESH_GUI_CLASS = "com.github.sleepypanda.feesh.utils.gui.FeeshGui";
    private static final String MOVE_GUIS_CLASS = "com.github.sleepypanda.feesh.utils.gui.MoveGuis";
    private static final String PERSISTENT_DATA_CLASS = "com.github.sleepypanda.feesh.utils.data.PersistentDataManager";

    @Override
    public String name() {
        return "Feesh (HUDs)";
    }

    @Override
    public int priority() {
        return 32;
    }

    @Override
    public void collect(AdapterContext ctx) {
        if (!ctx.isModLoaded(MOD_ID)) return;

        Class<?> feeshGuiClass = Reflect.findClass(FEESH_GUI_CLASS);
        if (feeshGuiClass == null) return;

        try {
            ModEntry mod = ctx.getOrCreateMod(MOD_ID);

            Class<?> moveGuisClass = Reflect.findClass(MOVE_GUIS_CLASS);
            if (moveGuisClass != null) {
                Object moveGuis = Reflect.getStaticField(moveGuisClass, "INSTANCE");
                if (moveGuis != null) {
                    ctx.registerNativeHud(MOD_ID, () -> Reflect.invoke(moveGuis, "moveAllGuis"));
                }
            }

            Class<?> pdmClass = Reflect.findClass(PERSISTENT_DATA_CLASS);
            Object pdm = pdmClass != null ? Reflect.getStaticField(pdmClass, "INSTANCE") : null;

            Object guisObj = Reflect.getStaticField(feeshGuiClass, "registeredGuis");
            if (!(guisObj instanceof Collection<?> guis)) return;

            int hudsAdded = collectGuis(ctx, mod, guis, pdm);
            if (hudsAdded > 0) {
                ctx.markHealthy(MOD_ID, name(), hudsAdded + " HUD overlays indexed via Feesh");
            }
        } catch (Throwable t) {
            ctx.reportFailure(MOD_ID, name(), t);
        }
    }

    int collectGuis(AdapterContext ctx, ModEntry mod, Collection<?> guis, Object persistentDataManager) {
        int count = 0;
        for (Object gui : guis) {
            if (gui == null) continue;
            try {
                Object keyObj = Reflect.invoke(gui, "getCoordsDataKey");
                if (!(keyObj instanceof String key) || key.isBlank()) continue;

                String displayName = SettingEntry.formatIdentifier(key);
                Object settingsKeyFn = Reflect.invoke(gui, "getSettingsKey");

                ctx.addHudWidget(HudWidget.builder()
                    .id(MOD_ID + ":hud:" + key)
                    .modId(MOD_ID)
                    .modName(mod.displayName())
                    .name(displayName)
                    .category("Fishing")
                    .enabled(
                        () -> settingsKeyFn == null || Boolean.TRUE.equals(Reflect.invoke(settingsKeyFn, "invoke")),
                        null
                    )
                    .position(
                        () -> toInt(Reflect.invoke(gui, "getX"), 10),
                        () -> toInt(Reflect.invoke(gui, "getY"), 10),
                        x -> Reflect.invoke(gui, "setX", x),
                        y -> Reflect.invoke(gui, "setY", y)
                    )
                    .size(
                        () -> estimateWidth(gui),
                        () -> estimateHeight(gui)
                    )
                    .scale(
                        () -> toDouble(Reflect.invoke(gui, "getScale"), 1.0),
                        s -> Reflect.invoke(gui, "setScale", (float) s)
                    )
                    .saveHook(() -> saveGuiCoords(persistentDataManager, gui, key))
                    .build());
                count++;
            } catch (Throwable ignored) {
            }
        }
        return count;
    }

    private static void saveGuiCoords(Object pdm, Object gui, String key) {
        if (pdm == null) return;
        int x = toInt(Reflect.invoke(gui, "getX"), 10);
        int y = toInt(Reflect.invoke(gui, "getY"), 10);
        float scale = (float) toDouble(Reflect.invoke(gui, "getScale"), 1.0);
        Object alignment = Reflect.invoke(gui, "getAlignment");
        Reflect.invoke(pdm, "updateOverlayCoordsData", key, x, y, scale, alignment);
    }

    private static int estimateWidth(Object gui) {
        Object sample = Reflect.invoke(gui, "getSampleLines");
        if (sample instanceof List<?> lines && !lines.isEmpty()) {
            int maxChars = 0;
            for (Object line : lines) {
                String clean = Reflect.stripFormatting(String.valueOf(line));
                if (clean.length() > maxChars) maxChars = clean.length();
            }
            if (maxChars > 0) {
                return Math.max(80, Math.min(260, maxChars * 6 + 10));
            }
        }
        return 120;
    }

    private static int estimateHeight(Object gui) {
        Object sample = Reflect.invoke(gui, "getSampleLines");
        if (sample instanceof List<?> lines && !lines.isEmpty()) {
            return Math.max(18, lines.size() * 11 + 4);
        }
        return 24;
    }

    private static int toInt(Object obj, int fallback) {
        return obj instanceof Number n ? n.intValue() : fallback;
    }

    private static double toDouble(Object obj, double fallback) {
        return obj instanceof Number n ? n.doubleValue() : fallback;
    }
}
