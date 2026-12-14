package dev.skyhub.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure parser and formatting helpers for {@code /skyhub module ...}.
 * Supports wildcard module paths (e.g. {@code skyrise.dungeons.*}),
 * hyphenated labels ({@code Easy-Terminals} &rarr; {@code Easy Terminals}),
 * slash-delimited nested paths ({@code Dungeons/Easy-Terminals}),
 * quoted strings ({@code "Combat & Diana"}), and subcommands ({@code hide}, {@code remove}, {@code list}, {@code reset}).
 */
public final class ModuleCommand {
    public enum Action {
        PLACE,
        HIDE,
        REMOVE,
        LIST,
        RESET,
        INVALID
    }

    public record Parsed(
        Action action,
        String path,
        String section,
        List<String> subsections,
        String error
    ) {
        public String targetDisplay() {
            if (action == Action.HIDE) return "Hidden";
            if (subsections == null || subsections.isEmpty()) return section;
            return section + " / " + String.join(" / ", subsections);
        }
    }

    public record Token(String value, boolean quoted, int startOffset, int endOffset) {}

    private ModuleCommand() {}

    public static Parsed parse(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank()) {
            return new Parsed(Action.LIST, "", "", List.of(), "");
        }
        List<Token> tokens = tokenize(rawArgs);
        if (tokens.isEmpty()) {
            return new Parsed(Action.LIST, "", "", List.of(), "");
        }

        String first = tokens.getFirst().value();
        String firstLower = first.toLowerCase(Locale.ROOT);

        if (firstLower.equals("list")) {
            return new Parsed(Action.LIST, "", "", List.of(), "");
        }
        if (firstLower.equals("reset") || firstLower.equals("clear")) {
            return new Parsed(Action.RESET, "", "", List.of(), "");
        }
        if (firstLower.equals("hide")) {
            if (tokens.size() < 2) {
                return invalid("Usage: /skyhub module hide <path>");
            }
            return new Parsed(Action.HIDE, tokens.get(1).value().trim(), "", List.of(), "");
        }
        if (firstLower.equals("remove") || firstLower.equals("rm") || firstLower.equals("delete")) {
            if (tokens.size() < 2) {
                return invalid("Usage: /skyhub module remove <path>");
            }
            return new Parsed(Action.REMOVE, tokens.get(1).value().trim(), "", List.of(), "");
        }

        if (tokens.size() < 2) {
            return invalid("Usage: /skyhub module <path> <section> [subsection]");
        }

        String path = first.trim();
        if (path.isEmpty()) {
            return invalid("Module path cannot be empty.");
        }

        List<String> targetSegments = new ArrayList<>();

        // Token 1: section (or Section/Sub1/Sub2)
        Token secTok = tokens.get(1);
        appendTargetToken(secTok, targetSegments);

        if (targetSegments.isEmpty()) {
            return invalid("Target section cannot be empty.");
        }

        // Remaining tokens (2..end): subsection(s)
        if (tokens.size() == 3) {
            appendTargetToken(tokens.get(2), targetSegments);
        } else if (tokens.size() > 3) {
            boolean anyQuotedOrSlash = false;
            for (int i = 2; i < tokens.size(); i++) {
                Token t = tokens.get(i);
                if (t.quoted() || t.value().contains("/")) {
                    anyQuotedOrSlash = true;
                    break;
                }
            }
            if (anyQuotedOrSlash) {
                for (int i = 2; i < tokens.size(); i++) {
                    appendTargetToken(tokens.get(i), targetSegments);
                }
            } else {
                // Multi-word unquoted subsection tail: e.g. "Easy Terminals" -> single subsection "Easy Terminals"
                StringBuilder joined = new StringBuilder();
                for (int i = 2; i < tokens.size(); i++) {
                    String part = formatUnquotedLabel(tokens.get(i).value());
                    if (!part.isEmpty()) {
                        if (!joined.isEmpty()) joined.append(' ');
                        joined.append(part);
                    }
                }
                if (!joined.isEmpty()) {
                    targetSegments.add(joined.toString());
                }
            }
        }

        String section = targetSegments.getFirst();
        List<String> subsections = targetSegments.size() > 1
            ? List.copyOf(targetSegments.subList(1, targetSegments.size()))
            : List.of();

        return new Parsed(Action.PLACE, path, section, subsections, "");
    }

    private static void appendTargetToken(Token token, List<String> out) {
        if (token.quoted()) {
            String v = token.value().trim();
            if (!v.isEmpty()) out.add(v);
            return;
        }
        String raw = token.value();
        if (raw.contains("/")) {
            for (String part : raw.split("/")) {
                String clean = formatUnquotedLabel(part);
                if (!clean.isEmpty()) out.add(clean);
            }
        } else {
            String clean = formatUnquotedLabel(raw);
            if (!clean.isEmpty()) out.add(clean);
        }
    }

    /**
     * Converts hyphen/underscore-separated CLI tokens into clean display names:
     * {@code Easy-Terminals} &rarr; {@code Easy Terminals}, {@code Combat-&-Diana} &rarr; {@code Combat & Diana}.
     */
    public static String formatUnquotedLabel(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String replaced = raw.replace('-', ' ').replace('_', ' ');
        return replaced.trim().replaceAll("\\s+", " ");
    }

    /** Formats a section/subsection title as a single tab-completable CLI token (spaces &rarr; hyphens). */
    public static String toHyphenToken(String title) {
        if (title == null || title.isBlank()) return "";
        return title.trim().replaceAll("\\s+", "-");
    }

    /** Extracts the owning mod ID prefix from a module/setting path, or null if wildcarded/invalid. */
    public static String extractModId(String path) {
        if (path == null || path.isBlank()) return null;
        String clean = path.trim();
        int dot = clean.indexOf('.');
        String first = dot >= 0 ? clean.substring(0, dot).trim() : clean;
        if (first.isEmpty() || first.contains("*")) return null;
        return first;
    }

    public static List<Token> tokenize(String input) {
        List<Token> tokens = new ArrayList<>();
        if (input == null || input.isEmpty()) return tokens;

        int i = 0;
        int len = input.length();
        while (i < len) {
            while (i < len && Character.isWhitespace(input.charAt(i))) i++;
            if (i >= len) break;

            int start = i;
            if (input.charAt(i) == '"') {
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < len) {
                    char c = input.charAt(i);
                    if (c == '\\' && i + 1 < len) {
                        sb.append(input.charAt(i + 1));
                        i += 2;
                    } else if (c == '"') {
                        i++;
                        break;
                    } else {
                        sb.append(c);
                        i++;
                    }
                }
                tokens.add(new Token(sb.toString(), true, start, i));
            } else {
                while (i < len && !Character.isWhitespace(input.charAt(i))) i++;
                tokens.add(new Token(input.substring(start, i), false, start, i));
            }
        }
        return tokens;
    }

    private static Parsed invalid(String error) {
        return new Parsed(Action.INVALID, "", "", List.of(), error);
    }
}
