package dev.skyhub.registry;

import dev.skyhub.model.ModCatalog;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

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

    private static final Set<String> FRAMEWORK_TAGS = Set.of("midnightlib", "moulconfig", "dandelion", "resourcefulconfig", "module");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s_./›>:-]+");

    private static String normalize(String text) {
        return SEPARATORS.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }

    public static boolean titleMatches(String title, String phrase) {
        return normalize(SearchQuery.splitWords(title)).equals(normalize(SearchQuery.splitWords(phrase)));
    }

    private record Document(SettingEntry entry, int depth, boolean moduleToggle, String title,
                            String[] words, String initials, String feature, String category, String section,
                            String mod, String modWords, String modId, String alias, List<String> tags, String description) {
        static Document of(SettingEntry entry) {
            String title = normalize(SearchQuery.splitWords(entry.name()));
            String feature = normalize(entry.leafContext());
            boolean moduleSuffix = title.endsWith(" (module)");
            if (moduleSuffix) title = title.substring(0, title.length() - " (module)".length());
            String[] words = title.split(" ");
            StringBuilder initials = new StringBuilder();
            for (String word : words) {
                if (!word.isEmpty()) initials.append(word.charAt(0));
            }
            boolean toggle = entry.type() == SettingType.BOOLEAN && switch (title) {
                case "enabled", "enable", "toggle", "active" -> true;
                default -> moduleSuffix || title.equals(feature) || title.equals("enable " + feature)
                    || title.equals("show " + feature);
            };
            return new Document(entry, (int) entry.modulePath().chars().filter(c -> c == '.').count(),
                toggle, title, words, initials.toString(), feature, normalize(entry.category()), normalize(entry.subcategory()),
                normalize(entry.modName()), normalize(SearchQuery.splitWords(entry.modName())), normalize(entry.modId()), normalize(ModCatalog.shortLabel(entry.modId(), entry.modName())),
                entry.searchTags().stream().map(FuzzySearchIndex::normalize).filter(tag -> !FRAMEWORK_TAGS.contains(tag)).toList(), normalize(entry.description()));
        }
    }

    private enum Quality { EXACT, DIRECT, INDIRECT }

    private record SearchMatch(Document document, int score, Quality quality) {
        SettingEntry entry() { return document.entry(); }
    }

    private final List<Document> documents;

    public FuzzySearchIndex(List<SettingEntry> entries) {
        documents = entries.stream().map(Document::of).toList();
    }

    public static List<SettingEntry> filter(List<SettingEntry> all, FilterOptions opts) {
        if (all == null || all.isEmpty()) return List.of();
        return new FuzzySearchIndex(all).search(opts);
    }

    public List<SettingEntry> search(FilterOptions opts) {
        SearchQuery parsed = SearchQuery.parse(opts.query());
        List<String> mods = parsed.mods().stream().map(FuzzySearchIndex::normalize).toList();
        String titleQuery = normalize(SearchQuery.splitWords(parsed.text()));
        if ((titleQuery.isEmpty() && !parsed.text().isEmpty()) || mods.contains("")) return List.of();
        String[] tokens = titleQuery.isEmpty() ? new String[0] : titleQuery.split(" ");
        String withoutMod = tokens.length > 1 ? titleQuery.substring(tokens[0].length() + 1) : titleQuery;
        List<SearchMatch> matches = new ArrayList<>(Math.min(documents.size(), 256));
        for (Document document : documents) {
            SettingEntry entry = document.entry();
            if (opts.selectedModId() != null && !opts.selectedModId().isBlank()
                && !opts.selectedModId().equals(entry.modId())) continue;
            if (!opts.modEnabled().test(entry.modId())) continue;
            if (!mods.isEmpty() && !matchesMods(document, mods)) continue;
            boolean modPrefix = tokens.length > 1 && (tokens[0].equals(document.modId())
                || tokens[0].equals(document.alias()) || tokens[0].equals(document.mod()));
            String phrase = modPrefix ? withoutMod : titleQuery;
            String modWords = document.modWords();
            if (titleQuery.length() > modWords.length() && titleQuery.startsWith(modWords)
                && titleQuery.charAt(modWords.length()) == ' ') {
                phrase = titleQuery.substring(modWords.length() + 1);
            }
            SearchMatch match = match(document, phrase, tokens);
            if (match != null) matches.add(match);
        }

        if (titleQuery.isEmpty() && mods.isEmpty()) {
            matches.sort(Comparator
                .comparing((SearchMatch m) -> !opts.favoriteModIds().contains(m.entry().modId()))
                .thenComparingInt(m -> ModCatalog.sortPriority(m.entry().modId()))
                .thenComparing(m -> m.entry().modName(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(m -> m.entry().category(), String.CASE_INSENSITIVE_ORDER)
                .thenComparing(m -> m.entry().name(), String.CASE_INSENSITIVE_ORDER));
        } else {
            matches.sort(Comparator
                .comparing(SearchMatch::quality)
                .thenComparingInt(m -> m.document().depth())
                .thenComparing(m -> !m.document().moduleToggle())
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

    private static boolean matchesMods(Document d, List<String> mods) {
        for (String mod : mods) {
            if (!d.mod().startsWith(mod) && !d.modId().startsWith(mod) && !d.alias().startsWith(mod)) return false;
        }
        return true;
    }

    private static int titleBonus(String title, String query) {
        return title.equals(query) ? 2000 : title.startsWith(query) ? 1200 : title.contains(query) ? 700 : 0;
    }

    private static SearchMatch match(Document d, String query, String[] tokens) {
        if (tokens.length == 0) return new SearchMatch(d, 0, Quality.DIRECT);
        int score = titleBonus(d.title(), query);
        if (d.moduleToggle()) score = Math.max(score, titleBonus(d.feature(), query));
        boolean exact = score == 2000;
        Quality quality = exact ? Quality.EXACT : Quality.DIRECT;
        for (String token : tokens) {
            int best = matchField(d.title(), token, 500, 320, 180);
            best = Math.max(best, matchField(d.category(), token, 240, 170, 100));
            best = Math.max(best, matchField(d.section(), token, 220, 150, 90));
            best = Math.max(best, matchField(d.mod(), token, 260, 180, 110));
            best = Math.max(best, matchField(d.modId(), token, 250, 170, 100));
            if (d.alias().startsWith(token)) best = Math.max(best, d.alias().equals(token) ? 260 : 180);
            for (String tag : d.tags()) best = Math.max(best, matchField(tag, token, 300, 200, 120));
            if (token.length() >= 2 && token.length() <= 3 && d.initials().equals(token)) best = Math.max(best, 280);
            if (best == 0 && SearchQuery.plural(token)) {
                String singular = token.substring(0, token.length() - 1);
                if (d.title().contains(singular) || d.category().contains(singular) || d.section().contains(singular)) best = 150;
            }
            if (best == 0) {
                // A passing mention or a guessed spelling should never bury a direct match.
                quality = Quality.INDIRECT;
                if (token.length() >= 4) best = matchField(d.description(), token, 110, 80, 60);
                if (token.length() >= 5) {
                    for (String word : d.words()) {
                        if (oneEditAway(word, token)) {
                            best = Math.max(best, 160);
                            break;
                        }
                    }
                }
                if (token.length() >= (tokens.length == 1 ? 3 : 4)) {
                    if (isCompactMatch(d.title(), token)) best = Math.max(best, 90);
                    if (tokens.length == 1 && (isCompactMatch(d.category(), token)
                        || isCompactMatch(d.section(), token))) best = Math.max(best, 45);
                }
                if (best == 0) return null;
            }
            score += best;
        }
        return new SearchMatch(d, score, quality);
    }

    // One insertion, deletion, substitution or adjacent transposition, without an edit-distance matrix.
    static boolean oneEditAway(String a, String b) {
        if (a.length() > b.length()) return oneEditAway(b, a);
        if (b.length() - a.length() > 1) return false;
        int i = 0;
        while (i < a.length() && a.charAt(i) == b.charAt(i)) i++;
        if (i == a.length()) return true;
        if (a.length() < b.length()) return a.regionMatches(i, b, i + 1, a.length() - i);
        if (a.regionMatches(i + 1, b, i + 1, a.length() - i - 1)) return true;
        return i + 1 < a.length() && a.charAt(i) == b.charAt(i + 1) && a.charAt(i + 1) == b.charAt(i)
            && a.regionMatches(i + 2, b, i + 2, a.length() - i - 2);
    }

    private static int matchField(String field, String token, int exact, int prefix, int contains) {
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
            return token.length() <= 2 ? 0 : contains;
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
