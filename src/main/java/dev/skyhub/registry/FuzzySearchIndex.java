package dev.skyhub.registry;

import dev.skyhub.model.ModCatalog;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.model.SettingType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Multi-signal fuzzy search engine over normalized SettingEntry items.
 * Supports multi-token queries (e.g. "odin term", "sh farm", "sb solver"),
 * exact/prefix boosts, acronym matching, and subsequence fuzzy matching.
 */
public final class FuzzySearchIndex {
    public record FilterOptions(
        String query,
        String selectedModId,
        Predicate<String> modEnabled,
        Set<String> favoriteModIds
    ) {
        public FilterOptions(String query, String selectedModId) {
            this(query, selectedModId, id -> true, Set.of());
        }

        public FilterOptions {
            modEnabled = modEnabled == null ? id -> true : modEnabled;
            favoriteModIds = favoriteModIds == null ? Set.of() : favoriteModIds;
        }
    }

    public record SearchMatch(SettingEntry entry, int score, int depth, boolean moduleToggle) {
        public SearchMatch(SettingEntry entry, int score) {
            this(entry, score, (int) entry.modulePath().chars().filter(c -> c == '.').count(),
                entry.type() == SettingType.BOOLEAN && switch (entry.name().toLowerCase(Locale.ROOT)) {
                    case "enabled", "enable", "toggle", "active" -> true;
                    default -> entry.name().endsWith(" (Module)");
                });
        }
    }

    private FuzzySearchIndex() {}

    public static List<SettingEntry> filter(List<SettingEntry> all, FilterOptions opts) {
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        String rawQuery = opts.query() == null ? "" : opts.query().trim().toLowerCase(Locale.ROOT);
        String[] tokens = rawQuery.isEmpty() ? new String[0] : rawQuery.split("\\s+");

        List<SearchMatch> matches = new ArrayList<>(Math.min(all.size(), 256));
        for (SettingEntry entry : all) {
            if (opts.selectedModId() != null && !opts.selectedModId().isBlank()
                && !opts.selectedModId().equals(entry.modId())) {
                continue;
            }
            if (!opts.modEnabled().test(entry.modId())) {
                continue;
            }

            if (tokens.length == 0) {
                int baseScore = 10000 - ModCatalog.sortPriority(entry.modId());
                matches.add(new SearchMatch(entry, baseScore));
                continue;
            }

            int score = scoreEntry(entry, rawQuery, tokens);
            if (score > 0) {
                if (opts.favoriteModIds().contains(entry.modId())) {
                    score += 30;
                }
                matches.add(new SearchMatch(entry, score));
            }
        }

        if (tokens.length == 0) {
            matches.sort(Comparator
                .comparing((SearchMatch m) -> !opts.favoriteModIds().contains(m.entry().modId()))
                .thenComparingInt(m -> ModCatalog.sortPriority(m.entry().modId()))
                .thenComparing(m -> m.entry().modName(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(m -> m.entry().category(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(m -> m.entry().name(), String.CASE_INSENSITIVE_ORDER));
        } else {
            matches.sort(Comparator
                .comparingInt(SearchMatch::depth)
                .thenComparing(SearchMatch::moduleToggle, Comparator.reverseOrder())
                .thenComparing(Comparator.comparingInt(SearchMatch::score).reversed())
                .thenComparing((SearchMatch m) -> !opts.favoriteModIds().contains(m.entry().modId()))
                .thenComparingInt(m -> ModCatalog.sortPriority(m.entry().modId()))
                .thenComparing(m -> m.entry().name(), String.CASE_INSENSITIVE_ORDER));
        }

        List<SettingEntry> out = new ArrayList<>(matches.size());
        for (SearchMatch m : matches) {
            out.add(m.entry());
        }
        return out;
    }

    public static int scoreEntry(SettingEntry entry, String fullQuery, String[] tokens) {
        String name = entry.name().toLowerCase(Locale.ROOT);
        String category = entry.category().toLowerCase(Locale.ROOT);
        String subcat = entry.subcategory().toLowerCase(Locale.ROOT);
        String modName = entry.modName().toLowerCase(Locale.ROOT);
        String modId = entry.modId().toLowerCase(Locale.ROOT);
        String shortLabel = ModCatalog.shortLabel(entry.modId(), entry.modName()).toLowerCase(Locale.ROOT);
        String desc = entry.description().toLowerCase(Locale.ROOT);

        int total = 0;

        // Full-query bonus on title
        if (name.equals(fullQuery)) {
            total += 2000;
        } else if (name.startsWith(fullQuery)) {
            total += 1200;
        } else if (name.contains(fullQuery)) {
            total += 700;
        }

        // Every token must match at least one searchable field (AND semantics).
        // For multi-token queries, restrict loose subsequence fuzzy matching to long tokens on title only
        // so queries like "auction prices api" don't pull in dozens of unrelated partial-subsequence hits.
        boolean multiToken = tokens.length >= 2;
        for (String token : tokens) {
            int bestTokenScore = 0;
            int nameFuzzy = (!multiToken || token.length() >= 4) ? 90 : 0;
            int catFuzzy = !multiToken ? 45 : 0;
            int subFuzzy = !multiToken ? 40 : 0;
            int tagFuzzy = !multiToken ? 50 : 0;

            bestTokenScore = Math.max(bestTokenScore, matchField(name, token, 500, 320, 180, nameFuzzy));
            bestTokenScore = Math.max(bestTokenScore, matchField(category, token, 240, 170, 100, catFuzzy));
            if (!subcat.isEmpty()) {
                bestTokenScore = Math.max(bestTokenScore, matchField(subcat, token, 220, 150, 90, subFuzzy));
            }
            bestTokenScore = Math.max(bestTokenScore, matchField(modName, token, 260, 180, 110, 0));
            bestTokenScore = Math.max(bestTokenScore, matchField(modId, token, 250, 170, 100, 0));
            if (shortLabel.equals(token) || shortLabel.startsWith(token)) {
                bestTokenScore = Math.max(bestTokenScore, shortLabel.equals(token) ? 260 : 180);
            }
            for (String tag : entry.searchTags()) {
                String t = tag.toLowerCase(Locale.ROOT);
                bestTokenScore = Math.max(bestTokenScore, matchField(t, token, 300, 200, 120, tagFuzzy));
            }
            if (!desc.isEmpty()) {
                bestTokenScore = Math.max(bestTokenScore, matchField(desc, token, 110, 80, 60, 0));
            }

            if (bestTokenScore == 0) {
                return 0;
            }
            total += bestTokenScore;
        }

        // Slight tie-break boost for currently ON settings
        if (entry.isCurrentlyOn()) {
            total += 15;
        }

        return total;
    }

    private static int matchField(String field, String token, int exact, int prefix, int contains, int fuzzy) {
        if (field.isEmpty() || token.isEmpty()) {
            return 0;
        }
        if (field.equals(token)) {
            return exact;
        }
        if (field.startsWith(token)) {
            return prefix;
        }
        int idx = field.indexOf(token);
        if (idx >= 0) {
            // Word boundary bonus
            char prev = field.charAt(idx - 1);
            if (prev == ' ' || prev == '_' || prev == '-' || prev == '/') {
                return contains + 60;
            }
            return contains;
        }
        if (fuzzy > 0 && token.length() >= 2 && isCompactMatch(field, token)) {
            // Favor denser subsequences
            int compactness = Math.max(1, field.length() - token.length());
            return Math.max(15, fuzzy - Math.min(fuzzy / 2, compactness * 2));
        }
        return 0;
    }

    // Keep abbreviations such as "pwdr" without matching letters scattered across a long config path.
    private static boolean isCompactMatch(String field, String token) {
        int maxSpan = token.length() * 2 - 1;
        for (int start = field.indexOf(token.charAt(0)); start >= 0; start = field.indexOf(token.charAt(0), start + 1)) {
            int matched = 1;
            int end = Math.min(field.length(), start + maxSpan);
            for (int i = start + 1; i < end; i++) {
                if (field.charAt(i) == token.charAt(matched) && ++matched == token.length()) return true;
            }
        }
        return false;
    }
}
