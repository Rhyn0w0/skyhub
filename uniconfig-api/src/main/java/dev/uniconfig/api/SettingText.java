package dev.uniconfig.api;

public final class SettingText {
    private SettingText() {}

    public static String normalizeForMatch(String raw) {
        if (raw == null || raw.isBlank()) {
            return " ";
        }
        StringBuilder out = new StringBuilder(raw.length() + 4);
        out.append(' ');
        boolean prevSpace = true;
        int len = raw.length();

        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            // Strip Minecraft formatting codes (§x)
            if (c == '\u00A7' && i + 1 < len) {
                i++;
                continue;
            }
            // Strip possessive 's / ’s (e.g. "Melody's Harp" -> "melody harp", "Jacob's" -> "jacob")
            if ((c == '\'' || c == '\u2019') && i + 1 < len
                && (raw.charAt(i + 1) == 's' || raw.charAt(i + 1) == 'S')
                && (i + 2 >= len || !Character.isLetterOrDigit(raw.charAt(i + 2)))) {
                i++;
                continue;
            }
            if (Character.isLetterOrDigit(c)) {
                if (!prevSpace && i > 0) {
                    char prev = raw.charAt(i - 1);
                    int outLen = out.length();
                    boolean prevTokenHasTwoLetters = outLen >= 2
                        && Character.isLetter(out.charAt(outLen - 1))
                        && Character.isLetter(out.charAt(outLen - 2));
                    if ((Character.isLowerCase(prev) && Character.isUpperCase(c))
                        || (Character.isLetter(prev) && prevTokenHasTwoLetters && Character.isDigit(c))
                        || (Character.isDigit(prev) && Character.isUpperCase(c))) {
                        out.append(' ');
                    }
                }
                out.append(Character.toLowerCase(c));
                prevSpace = false;
            } else if (!prevSpace) {
                out.append(' ');
                prevSpace = true;
            }
        }
        if (!prevSpace) {
            out.append(' ');
        }
        return out.toString();
    }
}
