package dev.skyhub.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optional curated metadata for well-known SkyBlock mods.
 * Provides mod accent colors, short badges, default display ordering,
 * and fallback native commands if a mod does not register a ModMenu screen.
 * Does NOT act as a whitelist — any installed mod discovered by SkyHub's adapters
 * is supported and can be toggled or favorited in SkyHub Mods.
 */
public final class ModCatalog {
    public record ModMeta(
        String modId,
        String shortLabel,
        int accentColor,
        int sortPriority,
        String nativeConfigCommand,
        String nativeHudCommand
    ) {}

    private static final Map<String, ModMeta> CATALOG = new LinkedHashMap<>();

    static {
        register("skyhanni", "SH", 0xFFF59E0B, 10, "sh", "shgui");
        register("skyblocker", "SB", 0xFF38BDF8, 20, "skyblocker config", "skyblocker hud");
        register("odin", "ODIN", 0xFFA855F7, 30, "odin", "odin hud");
        register("dungeonsguide", "DG", 0xFFD946EF, 35, "dg", null);
        register("skyocean", "OCEAN", 0xFF06B6D4, 40, "skyocean", "meowdding overlays");
        register("customscoreboard", "CSB", 0xFF22C55E, 50, "cs", "meowdding overlays");
        register("feesh", "FEESH", 0xFF3B82F6, 60, "feesh", "feesh moveAllGuis");
        register("skyblockpv", "PV", 0xFFEC4899, 70, "pv config", null);
        register("stella", "STELLA", 0xFFC084FC, 80, "stella", "stella hud");
        register("sbo", "SBO", 0xFFEAB308, 90, "sbo", "sbo hud");
        register("packcore", "PACK", 0xFFF97316, 100, "packcore", null);
        register("skyblock_enhancements", "SBE+", 0xFF10B981, 110, "sbe", null);
        register("skyrecipes", "REC", 0xFF14B8A6, 120, null, null);
        register("btrbz", "BTRBZ", 0xFFFBBF24, 130, "btrbz", null);
        register("marketguard", "MG", 0xFFEF4444, 140, "marketguard", null);
        register("scamscreener", "SCAM", 0xFFF43F5E, 150, "scamscreener", null);
        register("modernwarpmenu", "WARP", 0xFF8B5CF6, 160, null, null);
        register("enhanced_chat", "CHAT", 0xFF6366F1, 170, null, null);
        register("chatting", "CHAT", 0xFF6366F1, 172, null, null);
        register("chattweaks", "CHATT", 0xFF818CF8, 174, null, null);
        register("enhanced_storage", "STOR", 0xFF818CF8, 180, null, null);
        register("enhancedsoundcontrol", "SFX", 0xFF60A5FA, 190, null, null);
        register("better_hypixel_chat", "BHC", 0xFF34D399, 200, null, null);
        register("ping-offset-miner", "POM", 0xFF2DD4BF, 210, null, null);
        register("inventorybuttons", "INV", 0xFFFB923C, 220, null, null);
        register("scaleme", "SCALE", 0xFFA3E635, 230, null, null);
        register("compacting", "COMP", 0xFF94A3B8, 240, null, null);
        register("catharsis", "CATH", 0xFFE879F9, 250, null, null);
        register("iconographic", "ICON", 0xFF38BDF8, 255, null, null);
        register("firmament", "FIRM", 0xFF60A5FA, 260, "firm config", null);
    }

    private static void register(
        String modId,
        String shortLabel,
        int accentColor,
        int sortPriority,
        String nativeConfigCommand,
        String nativeHudCommand
    ) {
        CATALOG.put(modId, new ModMeta(modId, shortLabel, accentColor, sortPriority, nativeConfigCommand, nativeHudCommand));
    }

    private ModCatalog() {}

    public static ModMeta get(String modId) {
        return CATALOG.get(modId);
    }

    public static boolean hasNativeCommand(String modId) {
        ModMeta m = CATALOG.get(modId);
        return m != null && ((m.nativeConfigCommand() != null && !m.nativeConfigCommand().isBlank())
            || (m.nativeHudCommand() != null && !m.nativeHudCommand().isBlank()));
    }

    public static int accentColor(String modId) {
        ModMeta m = CATALOG.get(modId);
        if (m != null) {
            return m.accentColor();
        }
        // Deterministic pleasant pastel-ish color from modId hash
        int hash = Math.abs(modId.hashCode());
        int[] palette = {
            0xFF64748B, 0xFF38BDF8, 0xFF34D399, 0xFFA78BFA,
            0xFFFBBF24, 0xFFF472B6, 0xFF2DD4BF, 0xFFFB923C
        };
        return palette[hash % palette.length];
    }

    public static int sortPriority(String modId) {
        ModMeta m = CATALOG.get(modId);
        return m != null ? m.sortPriority() : 1000;
    }

    public static String shortLabel(String modId, String displayName) {
        ModMeta m = CATALOG.get(modId);
        if (m != null) {
            return m.shortLabel();
        }
        String src = displayName != null && !displayName.isBlank() ? displayName : modId;
        return src.length() <= 6 ? src.toUpperCase() : src.substring(0, 6).toUpperCase();
    }

    public static String nativeConfigCommand(String modId) {
        ModMeta m = CATALOG.get(modId);
        return m != null ? m.nativeConfigCommand() : null;
    }

    public static String nativeHudCommand(String modId) {
        ModMeta m = CATALOG.get(modId);
        return m != null ? m.nativeHudCommand() : null;
    }
}
