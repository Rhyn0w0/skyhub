package dev.skyhub.registry;

import dev.skyhub.model.HudWidget;
import dev.skyhub.model.ModCatalog;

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
        return SEPARATORS.matcher(text.toLowerCase(Locale.ROOT).replace("pet's", "pet").replace("pet’s", "pet")).replaceAll(" ").strip();
    }

    private record Document(HudWidget widget, String name, String[] words, String category,
                            String mod, String id, String alias, boolean pet) {
        static Document of(HudWidget w) {
            String name = normalize(w.name());
            return new Document(w, name, name.split(" "), normalize(w.category()), normalize(w.modName()),
                normalize(w.modId()), normalize(ModCatalog.shortLabel(w.modId(), w.modName())), PET_NAMES.contains(name.replaceFirst(" position$", "")));
        }

        boolean matchesMod(String prefix) {
            return mod.startsWith(prefix) || id.startsWith(prefix) || alias.startsWith(prefix);
        }

        int score(Query query, boolean inEditor) {
            for (String filter : query.mods()) if (!matchesMod(filter)) return -1;
            if (name.equals(query.raw())) return 1000;
            if (query.pet() && query.explicit() && !pet && query.terms().size() == 1) return -1;
            int score = 0;
            boolean titleHit = false;
            for (String token : query.terms()) {
                int best = 0;
                for (String word : words) {
                    if (word.equals(token)) best = 100;
                    else if (word.startsWith(token)) best = Math.max(best, 65);
                    else if (token.length() >= 4 && word.contains(token)) best = Math.max(best, 40);
                    else if (token.length() >= 5 && FuzzySearchIndex.oneEditAway(word, token)) best = Math.max(best, 25);
                }
                if (best > 0) titleHit = true;
                else if (query.pet() && pet && PET_WORDS.contains(token)) best = 50;
                else if (matchesMod(token) || mod.contains(" " + token)) best = 20;
                else if (inEditor && category.contains(token)) best = 10;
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
        static Query of(String raw) {
            List<String> terms = new ArrayList<>();
            List<String> mods = new ArrayList<>();
            boolean explicit = false;
            String normalized = normalize(raw);
            for (String token : normalized.split(" ")) {
                if (token.startsWith("@")) mods.add(token.substring(1));
                else if (HUD_WORDS.contains(token)) explicit = true;
                else if (!token.isEmpty() && !FILLER.contains(token)) terms.add(token.equals("pets") ? "pet" : token);
            }
            return new Query(normalized, terms, mods, String.join(" ", terms), explicit, terms.contains("pet"));
        }
    }

    public static boolean prefersHud(String raw, HudWidget first) {
        Query query = Query.of(raw);
        return query.explicit() || query.pet() || query.terms().contains("display")
            || normalize(first.name()).equals(query.phrase());
    }

    private record Match(HudWidget widget, int score, boolean favorite) {}
    private final List<Document> documents;

    public HudSearchIndex(List<HudWidget> widgets) {
        documents = widgets.stream().map(Document::of).toList();
    }

    public List<HudWidget> search(FuzzySearchIndex.FilterOptions options, Surface surface) {
        boolean inEditor = surface == Surface.EDITOR;
        Query query = Query.of(options.query() == null ? "" : options.query());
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
        // Leave room for setting controls unless the player explicitly requested HUDs.
        int limit = inEditor || query.explicit() ? matches.size() : 3;
        return matches.stream().limit(limit).map(Match::widget).toList();
    }
}
