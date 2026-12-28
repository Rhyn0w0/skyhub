package dev.uniconfig.api;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Normalized representation of a single setting across mods.
 */
public final class SettingEntry {
    private static final Pattern SUBCATEGORY_SPLIT = Pattern.compile("(?:\\s+[/\u203A>]\\s+|\\s*[\u203A>]\\s*)");
    private static final Pattern CAMEL_LOWER_UPPER = Pattern.compile("([a-z0-9])([A-Z])");
    private static final Pattern CAMEL_ACRONYM = Pattern.compile("([A-Z]+)([A-Z][a-z])");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");
    private static final Pattern LETTER_TO_DIGIT = Pattern.compile("(?<=[A-Za-z][a-z])(?=[0-9])");
    private final String id;
    private final String modId;
    private final String modName;
    private final String category;
    private final String subcategory;
    private final String name;
    private final String description;
    private final List<String> searchTags;
    private final SettingType type;
    private final SettingAccess access;
    private final double min;
    private final double max;
    private final double step;
    private final List<String> enumLabels;
    private final List<Object> enumValues;
    private final String modulePath;
    private final String settingPath;
    private final boolean secret;

    private SettingEntry(Builder b) {
        this.id = Objects.requireNonNull(b.id, "id");
        this.modId = Objects.requireNonNull(b.modId, "modId");
        this.modName = Objects.requireNonNull(b.modName, "modName");
        this.category = b.category != null && !b.category.isBlank() ? b.category : "General";
        this.subcategory = b.subcategory != null ? b.subcategory : "";
        this.name = Objects.requireNonNull(b.name, "name");
        this.description = b.description != null ? b.description : "";
        this.searchTags = b.searchTags != null ? List.copyOf(b.searchTags) : List.of();
        this.type = Objects.requireNonNull(b.type, "type");
        this.access = Objects.requireNonNull(b.access, "access");
        this.min = b.min;
        this.max = b.max;
        this.step = b.step > 0 ? b.step : (b.type == SettingType.INT ? 1.0 : 0.1);
        this.enumLabels = b.enumLabels != null ? List.copyOf(b.enumLabels) : List.of();
        this.enumValues = b.enumValues != null ? List.copyOf(b.enumValues) : List.of();
        this.modulePath = (b.modulePath != null && !b.modulePath.isBlank())
            ? b.modulePath
            : computeModulePath(this.modId, this.modName, this.category, this.subcategory);
        this.settingPath = (b.settingPath != null && !b.settingPath.isBlank())
            ? b.settingPath
            : computeSettingPath(this.modulePath, this.name);
        this.secret = b.secret;
    }

    public String id() { return id; }
    public String modId() { return modId; }
    public String modName() { return modName; }
    public String category() { return category; }
    public String subcategory() { return subcategory; }
    public String name() { return name; }
    public String description() { return description; }
    public List<String> searchTags() { return searchTags; }
    public SettingType type() { return type; }
    public double min() { return min; }
    public double max() { return max; }
    public double step() { return step; }
    public List<String> enumLabels() { return enumLabels; }
    public List<Object> enumValues() { return enumValues; }
    /** Canonical dot-separated module path, e.g. {@code skyhanni.dungeons.device_solvers}. */
    public String modulePath() { return modulePath; }
    /** Canonical dot-separated leaf setting path, e.g. {@code skyhanni.dungeons.device_solvers.enabled}. */
    public String settingPath() { return settingPath; }
    /** Whether this setting holds a sensitive string value that should be masked in previews. */
    public boolean isSecret() { return secret; }

    public static String slugifySegment(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String cleaned = stripMcFormatting(raw);
        // Split camelCase / PascalCase into snake_case (e.g. secretWaypoints -> secret_waypoints)
        String spaced = CAMEL_ACRONYM.matcher(CAMEL_LOWER_UPPER.matcher(cleaned).replaceAll("$1_$2"))
            .replaceAll("$1_$2")
            .toLowerCase(Locale.ROOT);
        String slug = NON_ALNUM.matcher(spaced).replaceAll("_");
        int start = 0;
        int end = slug.length();
        while (start < end && slug.charAt(start) == '_') start++;
        while (end > start && slug.charAt(end - 1) == '_') end--;
        return slug.substring(start, end);
    }

    private static String stripMcFormatting(String raw) {
        if (raw.indexOf('\u00A7') < 0) return raw.trim();
        StringBuilder out = new StringBuilder(raw.length());
        int len = raw.length();
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '\u00A7' && i + 1 < len) {
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString().trim();
    }

    /**
     * Builds a clean, language-independent canonical module path from mod ID plus
     * category/subcategory keys or display titles (stripping redundant {@code <modId>.config.} prefixes).
     */
    public static String computeModulePath(String modId, String modName, String category, String subcategory) {
        String modSeg = slugifySegment(modId);
        if (modSeg.isEmpty()) modSeg = modId.toLowerCase(Locale.ROOT);
        String modNameSeg = slugifySegment(modName);

        java.util.List<String> segs = new java.util.ArrayList<>(4);
        segs.add(modSeg);

        for (String cs : extractCanonicalSegments(modSeg, category)) {
            if (!cs.isEmpty() && !cs.equals(modSeg) && !cs.equals(modNameSeg) && !cs.equals(segs.getLast())) {
                segs.add(cs);
            }
        }

        if (subcategory != null && !subcategory.isBlank()) {
            String[] parts = SUBCATEGORY_SPLIT.split(subcategory);
            for (String p : parts) {
                java.util.List<String> subSegs = extractCanonicalSegments(modSeg, p);
                // Skip prefix overlap with already-added category segments (e.g. "dungeons.devices" under "dungeons")
                int overlap = 0;
                while (overlap < subSegs.size() && (1 + overlap) < segs.size()
                    && subSegs.get(overlap).equals(segs.get(1 + overlap))) {
                    overlap++;
                }
                for (int i = overlap; i < subSegs.size(); i++) {
                    String seg = subSegs.get(i);
                    if (!seg.isEmpty() && !seg.equals(segs.getLast())) {
                        segs.add(seg);
                    }
                }
            }
        }
        return String.join(".", segs);
    }

    private static java.util.List<String> extractCanonicalSegments(String modSeg, String raw) {
        if (raw == null || raw.isBlank()) return java.util.List.of();
        String s = raw.trim();
        // Dot-separated translation/config key (no spaces, contains dots)
        if (!s.contains(" ") && s.contains(".")) {
            String[] dotParts = s.split("\\.");
            java.util.List<String> out = new java.util.ArrayList<>(dotParts.length);
            for (String dp : dotParts) {
                String seg = slugifySegment(dp);
                if (!seg.isEmpty()) out.add(seg);
            }
            if (!out.isEmpty() && out.getFirst().equals(modSeg)) {
                out.removeFirst();
            }
            if (!out.isEmpty() && out.getFirst().equals("config")) {
                out.removeFirst();
            }
            if (out.size() > 1 && out.getLast().equals("config")) {
                out.removeLast();
            }
            return out;
        }
        String single = slugifySegment(s);
        return single.isEmpty() ? java.util.List.of() : java.util.List.of(single);
    }

    public static String computeSettingPath(String modulePath, String nameOrKey) {
        if (nameOrKey == null || nameOrKey.isBlank()) {
            return modulePath;
        }
        String s = nameOrKey.trim();
        String leaf = (!s.contains(" ") && s.contains("."))
            ? slugifySegment(s.substring(s.lastIndexOf('.') + 1))
            : slugifySegment(s);
        if (leaf.isEmpty()) {
            return modulePath;
        }
        return modulePath + "." + leaf;
    }

    private static final java.util.Set<String> GENERIC_CONTEXT_NAMES = java.util.Set.of(
        "general", "main", "misc", "miscellaneous", "other", "settings", "options",
        "default", "features", "config", "all", "modules", "helpers"
    );

    private static final java.util.Set<String> AMBIGUOUS_LEAF_NAMES = java.util.Set.of(
        "enabled", "enable", "disabled", "disable", "toggle", "active", "enabled/disabled",
        "color", "colour", "scale", "size", "mode", "style", "type", "sound", "play sound",
        "volume", "pitch", "delay", "duration", "cooldown", "interval", "timer", "highlight",
        "outline", "text", "title", "format", "message", "alert", "notification", "display",
        "show", "hide", "reset", "position", "offset", "opacity", "alpha", "width", "height",
        "radius", "range", "threshold", "limit", "count", "warning", "custom", "keybind",
        "hotkey", "waypoint", "waypoints", "tracer", "box", "glow", "announce", "auto",
        "chat message", "send message", "show overlay", "hide overlay", "apply custom style"
    );

    public String breadcrumb() {
        if (subcategory.isBlank() || subcategory.equalsIgnoreCase(category)) {
            return category;
        }
        return category + " \u203A " + subcategory;
    }

    /**
     * Returns the most specific non-generic parent label (from subcategory chain, falling back
     * to category) suitable for qualifying ambiguous leaf setting names in flat cross-mod views.
     */
    public String leafContext() {
        if (subcategory != null && !subcategory.isBlank()) {
            String[] parts = SUBCATEGORY_SPLIT.split(subcategory);
            for (int i = parts.length - 1; i >= 0; i--) {
                String p = parts[i].trim();
                if (!p.isBlank() && !GENERIC_CONTEXT_NAMES.contains(p.toLowerCase(Locale.ROOT))) {
                    return p;
                }
            }
        }
        if (category != null && !category.isBlank()) {
            String c = category.trim();
            if (!GENERIC_CONTEXT_NAMES.contains(c.toLowerCase(Locale.ROOT))) {
                return c;
            }
        }
        return "";
    }

    /**
     * Returns true when a setting's own name is too generic to stand alone outside its native
     * parent accordion/module (e.g. "Enabled", "Color", "Scale", "Lever Color", "Apply custom style").
     */
    public static boolean isAmbiguousName(String rawName) {
        if (rawName == null || rawName.isBlank()) return true;
        String lower = rawName.trim().toLowerCase(Locale.ROOT);
        if (AMBIGUOUS_LEAF_NAMES.contains(lower)) {
            return true;
        }
        if (lower.startsWith("only in ") || lower.startsWith("only when ")
            || lower.startsWith("only during ") || lower.startsWith("show in ")
            || lower.startsWith("hide in ") || lower.startsWith("autoreset ")) {
            return true;
        }
        // Short 2-word modifiers like "Text Color", "Box Color", "Lever Color", "Alert Sound"
        int firstSpace = lower.indexOf(' ');
        if (firstSpace > 0 && lower.indexOf(' ', firstSpace + 1) < 0) {
            String second = lower.substring(firstSpace + 1);
            if (second.equals("color") || second.equals("colour") || second.equals("sound")
                || second.equals("scale") || second.equals("delay") || second.equals("mode")
                || second.equals("style") || second.equals("opacity") || second.equals("size")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns this setting's name qualified with its parent feature/module context
     * (e.g. "Trinity Helper — Enabled", "Simon Says — Block Wrong Clicks") unless the name
     * already contains that context.
     */
    public String contextualName() {
        String ctx = leafContext();
        if (ctx.isEmpty()) {
            return name;
        }
        String normName = SettingText.normalizeForMatch(name);
        String normCtx = SettingText.normalizeForMatch(ctx);
        if (normCtx.length() > 2 && normName.contains(normCtx)) {
            return name;
        }
        return ctx + " \u2014 " + name;
    }

    /**
     * Returns {@link #contextualName()} if this setting has an ambiguous leaf name, else {@link #name()}.
     */
    public String contextualNameIfAmbiguous() {
        return isAmbiguousName(name) ? contextualName() : name;
    }

    public Object getValue() {
        try {
            return access.get();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public Object getDefaultValue() {
        try {
            return access.defaultValue();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public boolean getBooleanValue() {
        Object val = getValue();
        return val instanceof Boolean b && b;
    }

    public double getDoubleValue() {
        Object val = getValue();
        if (val instanceof Number n) {
            return n.doubleValue();
        }
        return min;
    }

    public String getStringValue() {
        Object val = getValue();
        return val == null ? "" : String.valueOf(val);
    }

    public int getColorValue() {
        Object val = getValue();
        if (val instanceof Number n) {
            return n.intValue();
        }
        if (val instanceof String s) {
            String hex = s.startsWith("#") ? s.substring(1) : s;
            try {
                int parsed = (int) Long.parseLong(hex, 16);
                return hex.length() <= 6 ? (0xFF000000 | parsed) : parsed;
            } catch (NumberFormatException ignored) {
            }
        }
        return 0xFFFFFFFF;
    }

    public boolean isCurrentlyOn() {
        Object val = getValue();
        return switch (type) {
            case BOOLEAN -> Boolean.TRUE.equals(val);
            case INT, FLOAT, DOUBLE -> val instanceof Number n && n.doubleValue() != 0.0;
            case STRING -> val instanceof String s && !s.isBlank();
            case ENUM -> {
                if (val == null) yield false;
                String s = val.toString().toUpperCase(Locale.ROOT);
                yield !s.equals("OFF") && !s.equals("NONE") && !s.equals("DISABLED");
            }
            case COLOR -> true;
            case ACTION -> false;
        };
    }

    public boolean isModified() {
        Object def = getDefaultValue();
        if (def == null) {
            return false;
        }
        Object cur = getValue();
        if (cur instanceof Number cn && def instanceof Number dn) {
            return Math.abs(cn.doubleValue() - dn.doubleValue()) > 1e-5;
        }
        return !Objects.equals(cur, def);
    }

    public boolean toggle() {
        if (type != SettingType.BOOLEAN) {
            return false;
        }
        return setAndSave(!getBooleanValue());
    }

    public boolean setNumeric(double raw) {
        double clamped = Math.max(min, Math.min(max, raw));
        Object boxed = switch (type) {
            case INT -> (int) Math.round(clamped);
            case FLOAT -> (float) clamped;
            case DOUBLE -> clamped;
            default -> null;
        };
        if (boxed == null) {
            return false;
        }
        return setAndSave(boxed);
    }

    public boolean stepNumeric(int direction) {
        return setNumeric(getDoubleValue() + (step * direction));
    }

    public boolean cycleEnum(int delta) {
        if (type != SettingType.ENUM || enumValues.isEmpty()) {
            return false;
        }
        Object current = getValue();
        int idx = 0;
        for (int i = 0; i < enumValues.size(); i++) {
            if (Objects.equals(enumValues.get(i), current)) {
                idx = i;
                break;
            }
        }
        int next = Math.floorMod(idx + delta, enumValues.size());
        return setAndSave(enumValues.get(next));
    }

    public boolean setString(String text) {
        if (type != SettingType.STRING) {
            return false;
        }
        return setAndSave(text == null ? "" : text);
    }

    public boolean triggerAction() {
        if (type != SettingType.ACTION) {
            return false;
        }
        return setAndSave(Boolean.TRUE);
    }

    public boolean reset() {
        Object def = getDefaultValue();
        if (def == null) {
            return false;
        }
        return setAndSave(def);
    }

    public boolean setAndSave(Object value) {
        try {
            boolean ok = access.set(value);
            if (ok) {
                access.save();
            }
            return ok;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public String formattedValue() {
        Object val = getValue();
        if (val == null) {
            return "—";
        }
        return switch (type) {
            case BOOLEAN -> Boolean.TRUE.equals(val) ? "ON" : "OFF";
            case INT -> String.valueOf(((Number) val).intValue());
            case FLOAT, DOUBLE -> {
                double d = ((Number) val).doubleValue();
                if (Math.abs(d - Math.rint(d)) < 1e-4) {
                    yield String.format(Locale.ROOT, "%.0f", d);
                }
                yield String.format(Locale.ROOT, "%.2f", d);
            }
            case ENUM -> {
                for (int i = 0; i < enumValues.size(); i++) {
                    if (Objects.equals(enumValues.get(i), val) && i < enumLabels.size()) {
                        yield enumLabels.get(i);
                    }
                }
                yield formatIdentifier(val.toString());
            }
            case STRING -> {
                String s = val.toString();
                yield secret ? (s.isEmpty() ? "" : "\u2022".repeat(Math.min(s.length(), 12))) : s;
            }
            case COLOR -> String.format(Locale.ROOT, "#%06X", getColorValue() & 0xFFFFFF);
            case ACTION -> "Run";
        };
    }

    public static String formatIdentifier(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        // Strip MC formatting codes (§x)
        String cleaned = stripMcFormatting(raw);
        if (cleaned.contains(" ")) {
            return cleaned;
        }
        String spaced = LETTER_TO_DIGIT.matcher(
            CAMEL_LOWER_UPPER.matcher(cleaned.replace('_', ' ').replace('-', ' ')).replaceAll("$1 $2")
        ).replaceAll(" ");
        StringBuilder out = new StringBuilder(spaced.length());
        boolean capNext = true;
        for (int i = 0; i < spaced.length(); i++) {
            char c = spaced.charAt(i);
            if (Character.isWhitespace(c)) {
                capNext = true;
                out.append(' ');
            } else if (capNext) {
                out.append(Character.toUpperCase(c));
                capNext = false;
            } else {
                out.append(Character.toLowerCase(c));
            }
        }
        return out.toString().trim();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String id;
        private String modId;
        private String modName;
        private String category = "General";
        private String subcategory = "";
        private String name;
        private String description = "";
        private List<String> searchTags = List.of();
        private SettingType type;
        private SettingAccess access;
        private double min = 0.0;
        private double max = 100.0;
        private double step = 1.0;
        private List<String> enumLabels = List.of();
        private List<Object> enumValues = List.of();
        private String modulePath;
        private String settingPath;
        private boolean secret;

        public Builder id(String id) { this.id = id; return this; }
        public Builder modId(String modId) { this.modId = modId; return this; }
        public Builder modName(String modName) { this.modName = modName; return this; }
        public Builder category(String category) { this.category = category; return this; }
        public Builder subcategory(String subcategory) { this.subcategory = subcategory; return this; }
        public Builder name(String name) { this.name = name; return this; }
        public Builder description(String description) { this.description = description; return this; }
        public Builder searchTags(List<String> tags) { this.searchTags = tags; return this; }
        public Builder type(SettingType type) { this.type = type; return this; }
        public Builder access(SettingAccess access) { this.access = access; return this; }
        public Builder modulePath(String modulePath) { this.modulePath = modulePath; return this; }
        public Builder settingPath(String settingPath) { this.settingPath = settingPath; return this; }
        public Builder secret(boolean secret) { this.secret = secret; return this; }
        public Builder range(double min, double max, double step) {
            this.min = min;
            this.max = max;
            this.step = step;
            return this;
        }
        public Builder enumOptions(List<String> labels, List<Object> values) {
            this.enumLabels = labels;
            this.enumValues = values;
            return this;
        }

        public SettingEntry build() {
            return new SettingEntry(this);
        }
    }
}
