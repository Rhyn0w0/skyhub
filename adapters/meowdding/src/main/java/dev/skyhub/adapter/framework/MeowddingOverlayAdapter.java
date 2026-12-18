package dev.skyhub.adapter.framework;

import dev.uniconfig.api.HudWidget;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;
import dev.uniconfig.runtime.ModEntry;
import dev.uniconfig.runtime.Reflect;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

import java.lang.reflect.Constructor;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Tier-1 Framework HUD Adapter for Meowdding-Lib Overlays.
 * Covers SkyOcean and CustomScoreboard HUD widgets in one shot, writing directly
 * to each Overlay's live Position and saving through ResourcefulConfig.
 */
public final class MeowddingOverlayAdapter implements ModAdapter {
    private static final String OVERLAYS_CLASS = "me.owdding.lib.overlays.Overlays";
    private static final String EDIT_SCREEN_CLASS = "me.owdding.lib.overlays.EditOverlaysScreen";

    @Override
    public String name() {
        return "Meowdding Overlays";
    }

    @Override
    public int priority() {
        return 56; // After ResourcefulConfig indexes CustomScoreboard alignment settings.
    }

    @Override
    public void collect(AdapterContext ctx) {
        Class<?> overlaysClass = Reflect.findClass(OVERLAYS_CLASS);
        if (overlaysClass == null) return;

        Object overlaysListObj = Reflect.getStaticField(overlaysClass, "overlays");
        if (!(overlaysListObj instanceof List<?> overlays)) return;

        Set<String> seenMods = new HashSet<>();

        for (int i = 0; i < overlays.size(); i++) {
            Object overlay = overlays.get(i);
            if (overlay == null) continue;

            try {
                Object modIdObj = Reflect.invoke(overlay, "getModId");
                String modId = modIdObj instanceof String s && !s.isBlank() ? s : "skyocean";
                ModEntry mod = ctx.getOrCreateMod(modId);

                if (seenMods.add(modId)) {
                    registerNativeHudScreen(ctx, modId);
                }

                String overlayName = Reflect.extractText(Reflect.invoke(overlay, "getName"));
                if (overlayName.isBlank()) {
                    overlayName = overlay.getClass().getSimpleName();
                }

                Object position = Reflect.invoke(overlay, "getPosition");
                if (position == null) continue;

                final String finalModId = modId;
                List<SettingEntry> alignments = modId.equals("customscoreboard")
                    ? ctx.settings().stream().filter(e -> e.modId().equals(modId))
                        .filter(e -> e.id().endsWith(":horizontal_alignment") || e.id().endsWith(":vertical_alignment"))
                        .filter(e -> e.enumValues().stream().anyMatch(MeowddingOverlayAdapter::isFreeMove))
                        .toList()
                    : List.of();
                ctx.addHudWidget(HudWidget.builder()
                    .id(modId + ":meow:" + i + ":" + overlayName)
                    .modId(modId)
                    .modName(mod.displayName())
                    .name(overlayName)
                    .category("Overlay")
                    .enabled(() -> Boolean.TRUE.equals(Reflect.invoke(overlay, "getEnabled")), null)
                    .position(
                        () -> toInt(Reflect.invoke(position, "component1"), 0) - anchorOffset(overlay, position),
                        () -> toInt(Reflect.invoke(position, "component2"), 0),
                        x -> {
                            for (SettingEntry alignment : alignments) {
                                if (!isFreeMove(alignment.getValue())) {
                                    alignment.enumValues().stream().filter(MeowddingOverlayAdapter::isFreeMove)
                                        .findFirst().ifPresent(alignment::setAndSave);
                                }
                            }
                            move(overlay, position, true, x);
                        },
                        y -> move(overlay, position, false, y)
                    )
                    .size(
                        () -> extractBound(overlay, true),
                        () -> extractBound(overlay, false)
                    )
                    .scale(
                        () -> toDouble(Reflect.invoke(position, "getScale"), 1.0),
                        s -> Reflect.invoke(overlay, "setScale", (float) s)
                    )
                    .resetHook(() -> Reflect.invoke(position, "resetPosition"))
                    .saveHook(() -> saveConfigsForMod(finalModId))
                    .build());
            } catch (Throwable ignored) {
            }
        }
    }

    private void registerNativeHudScreen(AdapterContext ctx, String modId) {
        Class<?> editClass = Reflect.findClass(EDIT_SCREEN_CLASS);
        if (editClass == null) return;
        ctx.registerNativeHud(modId, () -> {
            try {
                Minecraft mc = Minecraft.getInstance();
                Constructor<?> ctor = editClass.getConstructor(String.class, Screen.class);
                Object screen = ctor.newInstance(modId, mc.gui.screen());
                if (screen instanceof Screen s) {
                    mc.gui.setScreen(s);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private static boolean isFreeMove(Object value) {
        return value instanceof Enum<?> e && e.name().equals("FREE_MOVE");
    }

    private int anchorOffset(Object overlay, Object position) {
        Object alignment = Reflect.invoke(position, "getAlignment");
        if (!(alignment instanceof Enum<?> mode)) return 0;
        double width = extractBound(overlay, true) * toDouble(Reflect.invoke(position, "getScale"), 1);
        return switch (mode.name()) {
            case "CENTER" -> (int) Math.round(width / 2);
            case "END" -> (int) Math.round(width);
            default -> 0;
        };
    }

    private void move(Object overlay, Object position, boolean horizontal, int value) {
        // Overlay setters reject zero or full-screen bounds before the first in-world render.
        // Position stores a signed distance from the nearest edge, relative to its alignment.
        var window = Minecraft.getInstance().getWindow();
        int extent = horizontal ? window.getGuiScaledWidth() : window.getGuiScaledHeight();
        if (horizontal) value += anchorOffset(overlay, position);
        int offset = value < extent / 2 ? value : Math.min(-1, value - extent);
        Reflect.invoke(position, horizontal ? "setX" : "setY", offset);
    }

    private int extractBound(Object overlay, boolean width) {
        Object bounds = Reflect.invoke(overlay, "getBounds");
        if (bounds != null) {
            Object val = Reflect.invoke(bounds, width ? "getFirst" : "getSecond");
            int n = toInt(val, width ? 110 : 24);
            var window = Minecraft.getInstance().getWindow();
            int extent = width ? window.getGuiScaledWidth() : window.getGuiScaledHeight();
            if (n > 0 && n < extent) return Math.max(width ? 44 : 18, n);
        }
        return width ? 110 : 24;
    }

    private int toInt(Object obj, int fallback) {
        return obj instanceof Number n ? n.intValue() : fallback;
    }

    private double toDouble(Object obj, double fallback) {
        return obj instanceof Number n ? n.doubleValue() : fallback;
    }

    private static void saveConfigsForMod(String modId) {
        Class<?> configsClass = Reflect.findClass("com.teamresourceful.resourcefulconfig.common.config.Configurations");
        if (configsClass == null) return;
        Object instance = Reflect.getStaticField(configsClass, "INSTANCE");
        if (instance == null) return;
        Object ids = Reflect.invoke(instance, "getConfigsForMod", modId);
        if (ids instanceof Set<?> set) {
            for (Object idObj : set) {
                if (idObj instanceof String configId) {
                    Object cfg = Reflect.invoke(instance, "getConfig", configId);
                    if (cfg != null) {
                        Reflect.invoke(cfg, "save");
                    }
                }
            }
        }
    }
}
