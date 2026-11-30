package dev.skyhub.config;

import java.util.ArrayList;
import java.util.List;

/**
 * JSON-serializable schema for user-customized recursive SkyHub menu layouts
 * stored in {@code config/skyhub/menus/*.json}.
 */
public final class CustomMenuLayout {
    public String name = "Custom Menu";
    public String description = "";
    public List<MenuSection> sections = new ArrayList<>();
    /** Optional ID of a top-level section that receives any settings not matched by other sections. */
    public String catchAllSectionId = "general";

    public static final class MenuSection {
        public String id = "";
        public String title = "Section";
        public String subtitle = "";
        /** Hex color string like "#A855F7" or "0xFFA855F7". */
        public String color = "#38BDF8";
        public boolean dividerAfter = false;
        /** When true and no explicit child sections exist, auto-groups matched settings by mod/category. */
        public boolean autoGroupByMod = true;
        public MatchRule match = new MatchRule();
        /** Optional recursive child sections rendered as collapsible sub-sections. */
        public List<MenuSection> sections = new ArrayList<>();
    }

    public static final class MatchRule {
        /** Matches FeatureCategory enum names (e.g. "DUNGEONS", "MINING", "MOD_SETTINGS"). */
        public List<String> featureTypes = new ArrayList<>();
        /** Matches owning mod IDs (e.g. "skyhanni", "odin", "skyblocker"). */
        public List<String> mods = new ArrayList<>();
        /** Case-insensitive substring match against setting category/subcategory. */
        public List<String> categories = new ArrayList<>();
        /** Case-insensitive substring match against category, subcategory, name, description, or tags. */
        public List<String> keywords = new ArrayList<>();
        /** Exact setting IDs or glob patterns with '*' (e.g. "skyhanni:mc:garden.*"). */
        public List<String> ids = new ArrayList<>();
        /** Setting IDs or glob patterns to exclude from this section. */
        public List<String> excludeIds = new ArrayList<>();
        /** Mod IDs to exclude from this section. */
        public List<String> excludeMods = new ArrayList<>();

        public boolean hasPositiveMatchers() {
            return (featureTypes != null && !featureTypes.isEmpty())
                || (mods != null && !mods.isEmpty())
                || (categories != null && !categories.isEmpty())
                || (keywords != null && !keywords.isEmpty())
                || (ids != null && !ids.isEmpty());
        }
    }

    public static int parseColor(String hex, int fallback) {
        if (hex == null || hex.isBlank()) return fallback;
        String clean = hex.trim();
        if (clean.startsWith("#")) clean = clean.substring(1);
        else if (clean.startsWith("0x") || clean.startsWith("0X")) clean = clean.substring(2);
        try {
            int val = (int) Long.parseLong(clean, 16);
            return clean.length() <= 6 ? (0xFF000000 | val) : val;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
