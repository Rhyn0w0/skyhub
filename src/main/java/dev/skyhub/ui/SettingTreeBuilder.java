package dev.skyhub.ui;

import dev.skyhub.model.FeatureCategory;
import dev.skyhub.model.ModCatalog;
import dev.skyhub.model.SettingEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Builds a recursive collapsible section tree (iPad Settings style) from a flat list of
 * SettingEntry items and flattens visible rows based on currently expanded section keys.
 */
public final class SettingTreeBuilder {

    public record NoticeEntry(
        String id,
        String title,
        String detail,
        String badge,
        int accentColor,
        String actionLabel,
        String copyValue,
        String targetModId
    ) {}

    public static final class SectionNode {
        private final String key;
        private final String title;
        private final int depth;
        private final int accentColor;
        private final String modBadge; // non-null if this section represents a mod
        private String modulePath;     // optional canonical module path for copy/warnings display
        private boolean hideHeader;    // true for top-level unwrapped inline setting runs
        private final Map<String, SectionNode> children = new LinkedHashMap<>();
        private final List<NoticeEntry> notices = new ArrayList<>();
        private final List<SettingEntry> entries = new ArrayList<>();
        /** Optional interleaved sequence of SettingEntry and SectionNode preserving exact JSON order. */
        private final List<Object> orderedItems = new ArrayList<>();
        private int totalSettings;

        public SectionNode(String key, String title, int depth, int accentColor, String modBadge) {
            this.key = key;
            this.title = title;
            this.depth = depth;
            this.accentColor = accentColor;
            this.modBadge = modBadge;
        }

        public String key() { return key; }
        public String title() { return title; }
        public int depth() { return depth; }
        public int accentColor() { return accentColor; }
        public String modBadge() { return modBadge; }
        public String modulePath() { return modulePath; }
        public void setModulePath(String modulePath) { this.modulePath = modulePath; }
        public boolean hideHeader() { return hideHeader; }
        public void setHideHeader(boolean hideHeader) { this.hideHeader = hideHeader; }
        public Map<String, SectionNode> children() { return children; }
        public List<NoticeEntry> notices() { return notices; }
        public List<SettingEntry> entries() { return entries; }
        public int totalSettings() { return totalSettings; }
        public void setTotalSettings(int totalSettings) { this.totalSettings = totalSettings; }

        public void addOrderedEntry(SettingEntry entry) {
            if (entry == null) return;
            entries.add(entry);
            orderedItems.add(entry);
        }

        public void addOrderedChild(SectionNode child) {
            if (child == null) return;
            children.put(child.key(), child);
            orderedItems.add(child);
        }
    }

    public sealed interface VisibleRow permits SectionHeaderRow, SettingItemRow, NoticeItemRow {
        int depth();
        int height();
    }

    public record NoticeItemRow(
        NoticeEntry notice,
        int depth,
        boolean firstInGroup,
        boolean lastInGroup
    ) implements VisibleRow {
        @Override
        public int height() {
            return 38;
        }
    }

    public record SectionHeaderRow(
        SectionNode node,
        boolean expanded,
        int depth
    ) implements VisibleRow {
        @Override
        public int height() {
            return depth == 0 ? 30 : 26;
        }
    }

    public record SettingItemRow(
        SettingEntry entry,
        String displayTitle,
        int depth,
        boolean firstInGroup,
        boolean lastInGroup
    ) implements VisibleRow {
        public SettingItemRow(SettingEntry entry, int depth, boolean firstInGroup, boolean lastInGroup) {
            this(entry, entry.name(), depth, firstInGroup, lastInGroup);
        }

        @Override
        public int height() {
            return 38;
        }
    }

    private SettingTreeBuilder() {}

    /**
     * Builds top-level SectionNodes recursively from filtered settings.
     *
     * @param settings        matching settings
     * @param includeModRoot  true when viewing By Type or global search (groups by Mod -> Category -> Subcategories),
     *                        false when viewing a single selected Mod (groups by Category -> Subcategories)
     * @param redundantPrefix optional sidebar category title to skip if duplicated as the first segment
     */
    public static List<SectionNode> buildTree(
        List<SettingEntry> settings,
        boolean includeModRoot,
        FeatureCategory redundantPrefix
    ) {
        return buildTree(settings, includeModRoot, redundantPrefix != null ? redundantPrefix.displayName() : null, true);
    }

    /**
     * Builds top-level SectionNodes recursively from filtered settings, preserving native insertion order.
     *
     * @param settings        matching settings
     * @param includeModRoot  true when viewing By Type or global search (groups by Mod -> Category -> Subcategories),
     *                        false when viewing a single selected Mod (groups by Category -> Subcategories)
     * @param redundantPrefix optional sidebar category title to skip if duplicated as the first segment
     */
    public static List<SectionNode> buildTree(
        List<SettingEntry> settings,
        boolean includeModRoot,
        String redundantPrefix
    ) {
        return buildTree(settings, includeModRoot, redundantPrefix, false);
    }

    private static List<SectionNode> buildTree(
        List<SettingEntry> settings,
        boolean includeModRoot,
        String redundantPrefix,
        boolean stripAmpersandParts
    ) {
        if (settings == null || settings.isEmpty()) {
            return List.of();
        }

        Map<String, SectionNode> roots = new LinkedHashMap<>();
        String skipLower = redundantPrefix != null ? redundantPrefix.trim().toLowerCase(Locale.ROOT) : "";

        for (SettingEntry entry : settings) {
            List<String> segments = extractPathSegments(entry, includeModRoot, skipLower, stripAmpersandParts);
            if (segments.isEmpty()) {
                segments = List.of("General");
            }

            Map<String, SectionNode> level = roots;
            StringBuilder keyBuilder = new StringBuilder();
            SectionNode current = null;

            for (int depth = 0; depth < segments.size(); depth++) {
                String seg = segments.get(depth);
                if (!keyBuilder.isEmpty()) keyBuilder.append('\u001F');
                keyBuilder.append(seg.toLowerCase(Locale.ROOT));
                String key = keyBuilder.toString();

                boolean isModNode = includeModRoot && depth == 0;
                int accent = isModNode ? entry.modAccentColor() : SkyHubTheme.ACCENT_CYAN;
                String badge = isModNode ? ModCatalog.shortLabel(entry.modId(), entry.modName()) : null;

                final int d = depth;
                current = level.computeIfAbsent(key, k -> new SectionNode(k, seg, d, accent, badge));
                level = current.children;
            }

            if (current != null) {
                current.entries.add(entry);
                if (current.modulePath == null) {
                    current.modulePath = entry.modulePath();
                } else if (!current.modulePath.equals(entry.modulePath())) {
                    current.modulePath = commonPathPrefix(current.modulePath, entry.modulePath());
                }
            }
        }

        List<SectionNode> rootList = new ArrayList<>(roots.values());
        for (SectionNode root : rootList) {
            computeTotals(root);
        }

        // Preserve native insertion order from adapters / search results
        return rootList;
    }

    private static List<String> extractPathSegments(
        SettingEntry entry,
        boolean includeModRoot,
        String skipLower,
        boolean stripAmpersandParts
    ) {
        List<String> out = new ArrayList<>(4);
        if (includeModRoot) {
            out.add(entry.modName());
        }

        String cat = entry.category() != null ? entry.category().trim() : "";
        if (!cat.isBlank() && !isRedundant(cat, skipLower, stripAmpersandParts) && !cat.equalsIgnoreCase(entry.modName())) {
            out.add(cat);
        }

        String sub = entry.subcategory() != null ? entry.subcategory().trim() : "";
        if (!sub.isBlank()) {
            // Split nested subcategories like "A / B" or "A › B" without breaking names like "Bazaar/AH"
            String[] parts = sub.split("(?:\\s+[/\u203A>]\\s+|\\s*[\u203A>]\\s*)");
            for (String p : parts) {
                String trimmed = p.trim();
                if (trimmed.isBlank()) continue;
                // Only strip & subparts when viewing By Type; in single-mod scoped views preserve distinct subsections like "Chat" under "Chat & Party"
                if (stripAmpersandParts && isRedundant(trimmed, skipLower, true)) continue;
                if (!stripAmpersandParts && !skipLower.isEmpty() && trimmed.equalsIgnoreCase(skipLower)) continue;
                if (!out.isEmpty() && out.getLast().equalsIgnoreCase(trimmed)) continue;
                out.add(trimmed);
            }
        }

        // Ensure at least one section header exists
        if (out.isEmpty()) {
            out.add((!cat.isBlank() && !isRedundant(cat, skipLower, stripAmpersandParts)) ? cat : "General");
        }
        return out;
    }

    private static boolean isRedundant(String segment, String skipLower, boolean stripAmpersandParts) {
        if (skipLower.isEmpty()) return false;
        String lower = segment.toLowerCase(Locale.ROOT);
        if (lower.equals(skipLower)) return true;
        if (stripAmpersandParts && skipLower.contains("&")) {
            for (String part : skipLower.split("&")) {
                if (lower.equals(part.trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int computeTotals(SectionNode node) {
        int sum = node.entries.size() + node.notices.size();
        String derivedPath = node.modulePath;
        for (SectionNode child : node.children.values()) {
            sum += computeTotals(child);
            if (child.modulePath != null) {
                derivedPath = derivedPath == null ? child.modulePath : commonPathPrefix(derivedPath, child.modulePath);
            }
        }
        if (node.modulePath == null && derivedPath != null) {
            node.modulePath = derivedPath;
        }
        node.totalSettings = sum;
        return sum;
    }

    private static String commonPathPrefix(String a, String b) {
        if (a == null || b == null) return null;
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int len = Math.min(pa.length, pb.length);
        List<String> common = new ArrayList<>(len);
        for (int i = 0; i < len; i++) {
            if (pa[i].equals(pb[i])) {
                common.add(pa[i]);
            } else {
                break;
            }
        }
        return common.isEmpty() ? null : String.join(".", common);
    }

    /**
     * Flattens visible section headers and setting rows respecting collapsed/expanded state.
     * When {@code forceExpandAll} is true (e.g. active search query), all sections render expanded.
     */
    public static List<VisibleRow> flatten(
        List<SectionNode> roots,
        Set<String> expandedKeys,
        boolean forceExpandAll
    ) {
        List<VisibleRow> rows = new ArrayList<>();
        for (SectionNode root : roots) {
            flattenNode(root, expandedKeys, forceExpandAll, rows);
        }
        return rows;
    }

    private static void flattenNode(
        SectionNode node,
        Set<String> expandedKeys,
        boolean forceExpandAll,
        List<VisibleRow> out
    ) {
        int itemDepth;
        if (node.hideHeader()) {
            itemDepth = node.depth();
        } else {
            boolean expanded = forceExpandAll || expandedKeys.contains(node.key());
            out.add(new SectionHeaderRow(node, expanded, node.depth()));
            if (!expanded) {
                return;
            }
            itemDepth = node.depth() + 1;
        }

        // Direct notice rows (e.g. adapter issues / stale paths in Warnings)
        List<NoticeEntry> notices = node.notices();
        int noticeCount = notices.size();
        for (int i = 0; i < noticeCount; i++) {
            out.add(new NoticeItemRow(notices.get(i), itemDepth, i == 0, i == noticeCount - 1));
        }

        String parentTitle = node.hideHeader() ? "" : (node.title() != null ? node.title().trim() : "");

        // When explicit interleaved order is recorded, emit consecutive setting runs & child sections in exact order
        if (!node.orderedItems.isEmpty()) {
            Map<String, Integer> siblingNameCounts = new LinkedHashMap<>(node.entries.size());
            for (SettingEntry e : node.entries) {
                siblingNameCounts.merge(e.name().trim().toLowerCase(Locale.ROOT), 1, Integer::sum);
            }

            List<SettingEntry> pendingRun = new ArrayList<>();
            for (Object item : node.orderedItems) {
                if (item instanceof SettingEntry e) {
                    pendingRun.add(e);
                } else if (item instanceof SectionNode child) {
                    flushSettingRun(pendingRun, parentTitle, siblingNameCounts, itemDepth, out);
                    flattenNode(child, expandedKeys, forceExpandAll, out);
                }
            }
            flushSettingRun(pendingRun, parentTitle, siblingNameCounts, itemDepth, out);
            return;
        }

        // Default mode: direct settings first as a grouped iPad-style inset card, then recursive child sections
        List<SettingEntry> entries = node.entries();
        int count = entries.size();
        Map<String, Integer> siblingNameCounts = new LinkedHashMap<>(count);
        for (SettingEntry e : entries) {
            siblingNameCounts.merge(e.name().trim().toLowerCase(Locale.ROOT), 1, Integer::sum);
        }
        flushSettingRun(new ArrayList<>(entries), parentTitle, siblingNameCounts, itemDepth, out);

        for (SectionNode child : node.children().values()) {
            flattenNode(child, expandedKeys, forceExpandAll, out);
        }
    }

    private static void flushSettingRun(
        List<SettingEntry> run,
        String parentTitle,
        Map<String, Integer> siblingNameCounts,
        int depth,
        List<VisibleRow> out
    ) {
        int count = run.size();
        for (int i = 0; i < count; i++) {
            SettingEntry e = run.get(i);
            String title = resolveRowDisplayTitle(e, parentTitle, siblingNameCounts);
            out.add(new SettingItemRow(e, title, depth, i == 0, i == count - 1));
        }
        run.clear();
    }

    private static String resolveRowDisplayTitle(
        SettingEntry entry,
        String parentSectionTitle,
        Map<String, Integer> siblingNameCounts
    ) {
        String leafCtx = entry.leafContext();
        // If this row is already sitting directly under a section header named after its leaf context,
        // keep the concise leaf name (e.g. "Enabled" under "▸ Trinity Helper").
        if (!leafCtx.isEmpty() && leafCtx.equalsIgnoreCase(parentSectionTitle)) {
            return entry.name();
        }
        boolean duplicateInSection = siblingNameCounts.getOrDefault(entry.name().trim().toLowerCase(Locale.ROOT), 0) > 1;
        if (duplicateInSection || SettingEntry.isAmbiguousName(entry.name())) {
            return entry.contextualName();
        }
        return entry.name();
    }
}
