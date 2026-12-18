package dev.skyhub.registry;

import dev.skyhub.model.ModCatalog;
import dev.uniconfig.api.HudWidget;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Shared by the settings search and the HUD editor. Indexing never reads live widget state. */
public final class HudSearchIndex {
    public enum Surface { HUB, EDITOR }

    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}@]+");
    private static final Set<String> HUD_WORDS = Set.of("hud", "huds", "widget", "widgets", "overlay", "overlays");
    private static final Set<String> FILLER = Set.of("a", "the", "my", "of", "and", "that", "says", "shows", "little", "on", "screen", "show", "me");
    private static final Set<String> PET_NAMES = Set.of("pet", "pet display", "general pet display", "pet hud", "pet overlay");
    private static final Set<String> PET_WORDS = Set.of("active", "current", "equipped", "summoned", "name", "level", "lvl", "display", "info", "bar");

    private static String normalize(String text) {
        return SEPARATORS.matcher(SearchQuery.splitWords(text).toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }

    private record Document(HudWidget widget, String name, String[] words, String category,
                            String mod, String modWords, String id, String alias, boolean pet) {
        static Document of(HudWidget w) {
            String name = normalize(w.name());
            return new Document(w, name, name.split(" "), normalize(w.category()), normalize(w.modName().toLowerCase(Locale.ROOT)),
                normalize(w.modName()), normalize(w.modId()), normalize(ModCatalog.shortLabel(w.modId(), w.modName())), isPetDisplay(name));
        }

        private static boolean isPetDisplay(String name) {
            String title = name.replaceFirst(" position$", "");
            return PET_NAMES.contains(title) || title.endsWith(" pet") || title.startsWith("pet ")
                || title.contains(" pet display");
        }

        boolean matchesMod(String prefix) {
            return mod.startsWith(prefix) || id.startsWith(prefix) || alias.startsWith(prefix);
        }

        int score(Query query, boolean inEditor) {
            for (String filter : query.mods()) if (!matchesMod(filter)) return -1;
            if (name.equals(query.raw())) return 1000;
            if (inEditor && query.terms().isEmpty() && !query.raw().isEmpty()) {
                if (name.contains(query.raw())) return 100;
                if (mod.contains(query.raw()) || id.contains(query.raw())
                    || !query.explicit() && category.contains(query.raw())) return 10;
                return -1;
            }
            if (!inEditor && query.explicit() && query.terms().isEmpty()) {
                if (query.raw().contains("overlay")) return name.contains("overlay") ? 100 : -1;
                return name.contains("hud") || name.contains("widget") ? 100 : 0;
            }
            if (!inEditor && query.pet() && query.explicit() && !pet && query.terms().size() == 1) return -1;
            int score = 0;
            boolean titleHit = false;
            for (String token : query.terms()) {
                int best = 0;
                for (String word : words) {
                    if (word.equals(token)) best = 100;
                    else if (word.startsWith(token)) best = Math.max(best, 65);
                    else if (SearchQuery.plural(token) && word.equals(token.substring(0, token.length() - 1))) best = Math.max(best, 80);
                    else if ((inEditor || token.length() >= 4) && word.contains(token)) best = Math.max(best, 40);
                    else if (token.length() >= 5 && FuzzySearchIndex.oneEditAway(word, token)) best = Math.max(best, 25);
                }
                if (best > 0) titleHit = true;
                else if (query.pet() && pet && PET_WORDS.contains(token)) best = 50;
                else if (matchesMod(token) || modWords.contains(" " + token)) best = 20;
                else if (inEditor && (category.contains(token) || mod.contains(token) || id.contains(token))) best = 10;
                else return -1;
                score += best;
            }
            if (!inEditor && !titleHit && !query.explicit()) return -1;
            if (name.equals(query.phrase())) score += 200;
            // A display is a stronger match for an explicit HUD request than the bare subject.
            if (query.explicit() && name.equals(query.phrase() + " display")) score += 250;
            if (name.startsWith(query.phrase() + " ")) score += 40;
            if (query.pet() && name.equals("pet display")) score += 50;
            return score;
        }
    }

    private record Query(String raw, List<String> terms, List<String> mods, String phrase, boolean explicit, boolean pet) {
        static Query of(SearchQuery parsed) {
            List<String> terms = new ArrayList<>();
            List<String> mods = parsed.mods().stream().map(m -> normalize(m.toLowerCase(Locale.ROOT))).toList();
            boolean explicit = false;
            String normalized = normalize(parsed.text());
            for (String token : normalized.split(" ")) {
                if (HUD_WORDS.contains(token)) explicit = true;
                else if (!token.isEmpty() && !FILLER.contains(token)) terms.add(token.equals("pets") ? "pet" : token);
            }
            // Keep matches visible as a player types or backspaces through "pet hud".
            if (terms.size() > 1 && normalized.endsWith(" " + terms.getLast()) && "hud".startsWith(terms.getLast())) {
                terms.removeLast();
                explicit = true;
            }
            return new Query(normalized, terms, mods, String.join(" ", terms), explicit, terms.contains("pet"));
        }
    }

    public static boolean prefersHud(String raw, HudWidget first) {
        Query query = Query.of(SearchQuery.parse(raw));
        if (query.terms().isEmpty()) return false;
        return query.explicit() || (query.terms().size() > 1
            && (query.pet() || normalize(first.name()).equals(query.raw())));
    }

    private record Match(HudWidget widget, int score, boolean favorite) {}
    private final List<Document> documents;

    public HudSearchIndex(List<HudWidget> widgets) {
        documents = widgets.stream().map(Document::of).toList();
    }

    public List<HudWidget> search(FuzzySearchIndex.FilterOptions options, Surface surface) {
        boolean inEditor = surface == Surface.EDITOR;
        SearchQuery parsed = SearchQuery.parse(options.query());
        Query query = Query.of(parsed);
        if (query.raw().isEmpty() && !parsed.text().isEmpty()) return List.of();
        if (query.mods().contains("") || query.raw().equals("@")) return List.of();
        if (!inEditor && !query.explicit() && query.phrase().length() < 3) return List.of();
        var matches = new ArrayList<Match>();
        for (Document doc : documents) {
            String id = doc.widget().modId();
            if (options.selectedModId() != null && !options.selectedModId().isBlank() && !options.selectedModId().equals(id)) continue;
            if (!options.modEnabled().test(id)) continue;
            int score = doc.score(query, inEditor);
            if (score >= 0) matches.add(new Match(doc.widget(), score, options.favoriteModIds().contains(id)));
        }
        matches.sort(Comparator.comparingInt(Match::score).reversed().thenComparing(m -> !m.favorite())
            .thenComparing(m -> m.widget().name(), String.CASE_INSENSITIVE_ORDER));
        // Generic requests such as "show HUD" must leave room for matching settings.
        boolean specificHud = query.explicit() && !query.terms().isEmpty();
        int limit = inEditor || specificHud ? matches.size() : 3;
        return matches.stream().limit(limit).map(Match::widget).toList();
    }
}
