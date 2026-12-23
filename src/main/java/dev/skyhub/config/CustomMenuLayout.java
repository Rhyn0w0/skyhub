package dev.skyhub.config;

import java.util.ArrayList;
import java.util.List;

/**
 * Schema for SkyHub's explicit module-path menu layouts (bundled {@code default.jsonc}
 * and user/modpack layouts stored in {@code config/skyhub/menus/*.json} or {@code *.jsonc}).
 */
public final class CustomMenuLayout {
    public String name = "";
    public String description = "";
    /** Top-level sidebar sections in display order. */
    public List<ExplicitSection> explicitSections = new ArrayList<>();
    /** Module/setting paths hidden from the SkyHub menu & default search. */
    public List<String> hidden = new ArrayList<>();

    public boolean hasContent() {
        return (explicitSections != null && !explicitSections.isEmpty())
            || (hidden != null && !hidden.isEmpty());
    }

    public static final class ExplicitSection {
        public String id = "";
        public String title = "Section";
        public String subtitle = "";
        /** Optional hex color string like "#A855F7" or "0xFFA855F7". */
        public String color = "";
        public boolean dividerAfter = false;
        /** If true, section is only shown during debugging/dev launches (and absorbs Warnings). */
        public boolean devOnly = false;
        public List<ExplicitItem> items = new ArrayList<>();
    }

    public sealed interface ExplicitItem permits ModuleRef, SubsectionRef, ModuleDef {}

    /** Reference to a module/category/setting path with an optional custom display label. */
    public record ModuleRef(String path, String customLabel) implements ExplicitItem {}

    /** Nested collapsible subsection inside a section. */
    public record SubsectionRef(ExplicitSection section) implements ExplicitItem {}

    /**
     * Explicit cohesive module definition combining one or more setting/module paths,
     * optional description, primary toggle, and linked HUD widget selectors.
     */
    public record ModuleDef(
        String id,
        String title,
        String description,
        String color,
        List<String> settings,
        List<String> huds,
        String togglePath
    ) implements ExplicitItem {}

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
