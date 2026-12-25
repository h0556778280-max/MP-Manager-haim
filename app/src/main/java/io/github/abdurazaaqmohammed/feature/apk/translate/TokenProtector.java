package io.github.abdurazaaqmohammed.feature.apk.translate;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces the parts of a string that a translation model must not change
 * (format specifiers, tags, links, protected words) with tokens.
 */
public final class TokenProtector {

    private static final String PARTS = "</?[A-Za-z][^<>]*>"
            + "|%(?:\\d+\\$)?[-+#0,(]*\\d*(?:\\.\\d+)?(?:[tT][A-Za-z]|[bBhHsScCdoxXeEfgGaAn%])"
            + "|\\$\\{[^{}]+\\}|\\{\\{[^{}]+\\}\\}|\\{[A-Za-z0-9_.-]*\\}"
            + "|\\\\(?:u[0-9A-Fa-f]{4}|.)|\\n|\\t"
            + "|&(?:#\\d+|#x[0-9A-Fa-f]+|[A-Za-z]+);"
            + "|[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s<]+"
            + "|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}";
    private static final Pattern TOKEN = Pattern.compile("__MP\\d+__");

    public final String protectedText;
    private final List<String> originals;

    private TokenProtector(String protectedText, List<String> originals) {
        this.protectedText = protectedText;
        this.originals = originals;
    }

    public static TokenProtector protect(String text, List<String> terms) {
        StringBuilder pattern = new StringBuilder(PARTS);
        if (terms != null) {
            for (String term : terms) {
                if (term.trim().isEmpty()) continue;
                pattern.append("|(?<![\\p{L}\\p{N}])(?i:").append(Pattern.quote(term.trim()))
                        .append(")(?![\\p{L}\\p{N}])");
            }
        }
        Matcher matcher = Pattern.compile(pattern.toString()).matcher(text);
        StringBuffer out = new StringBuffer();
        List<String> originals = new ArrayList<>();
        while (matcher.find()) {
            matcher.appendReplacement(out, "__MP" + originals.size() + "__");
            originals.add(matcher.group());
        }
        matcher.appendTail(out);
        return new TokenProtector(out.toString(), originals);
    }

    /** Returns the text with the original parts, or null if a token is absent, double, or new. */
    public String restore(String translated) {
        if (translated == null) return null;
        boolean[] seen = new boolean[originals.size()];
        Matcher matcher = TOKEN.matcher(translated);
        StringBuffer out = new StringBuffer();
        int count = 0;
        while (matcher.find()) {
            String token = matcher.group();
            int index;
            try {
                index = Integer.parseInt(token.substring(4, token.length() - 2));
            } catch (NumberFormatException e) {
                return null;
            }
            if (index >= originals.size() || seen[index]) return null;
            seen[index] = true;
            count++;
            matcher.appendReplacement(out, Matcher.quoteReplacement(originals.get(index)));
        }
        matcher.appendTail(out);
        return count == originals.size() ? out.toString() : null;
    }
}
