package dev.skyhub.registry;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Extract mod filters before splitting paths so punctuation in mod IDs stays part of the filter. */
public record SearchQuery(String text, List<String> mods) {
    private static final Pattern POSSESSIVE = Pattern.compile("(?iu)(?<=\\p{L})['’]s\\b");
    private static final Pattern CAMEL_CASE = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");

    public static SearchQuery parse(String raw) {
        List<String> mods = new ArrayList<>();
        List<String> words = new ArrayList<>();
        if (raw != null) {
            for (String part : raw.strip().split("\\s+")) {
                if (part.startsWith("@") && part.length() > 1) mods.add(part.substring(1));
                else if (!part.isEmpty()) words.add(part);
            }
        }
        return new SearchQuery(String.join(" ", words), List.copyOf(mods));
    }

    static String splitWords(String text) {
        return CAMEL_CASE.matcher(POSSESSIVE.matcher(text).replaceAll("")).replaceAll(" ");
    }

    static boolean plural(String token) {
        return token.length() >= 4 && token.endsWith("s") && !token.endsWith("ss");
    }
}
