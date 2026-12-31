package com.snoworca.naruserve.internal;

import java.util.Locale;

/**
 * Tells whether a prefix that must be escaped to match can be cut in one way only. Some characters arrive bare or escaped,
 * such as '|' and '@', and a route can be written either way. Such a character is safe only in a segment without a
 * parameter that no optional group or wildcard precedes: every spelling compares it with the same segment there.
 */
// @req SEC-ROUTE-001 AC-16
final class SentPrefix {

    private SentPrefix() {
    }

    /**
     * Whether the values of {@code source}, whose {@link CoveringPath.Form#SENT} pattern is {@code sent}, are the same
     * for every spelling. {@code movable}: the prefix has alternatives or no fixed start. {@code sensitive}: a route tells %ea
     * from %EA.
     */
    static boolean isCutInOneWay(String source, String sent, boolean movable, boolean sensitive) {
        return !twoSpellingsAtAValue(sent, movable, sensitive) && !bareInAGroup(source);
    }

    /** Whether {@code sent} can end at more than one place of a path: it holds an optional group or a wildcard. */
    // @req SEC-ROUTE-002 AC-2
    static boolean hasMovableEnd(String sent) {
        for (int i = 0; i < sent.length(); i++) {
            char c = sent.charAt(i);
            if (c == '{' || c == '*') {
                return true;
            }
            if (c == '\\') {
                i++;
            } else if (c == ':') {
                i = endOfName(sent, i);
            }
        }
        return false;
    }

    private static boolean twoSpellingsAtAValue(String sent, boolean startMovable, boolean sensitive) {
        boolean movable = startMovable;
        boolean parameter = false;
        boolean literal = false;
        for (int i = 0; i < sent.length(); i++) {
            char c = sent.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '/') {
                parameter = false;
                literal = false;
            } else if (c == '{') {
                movable = true;
            } else if (c == ':' || c == '*') {
                if (literal) {
                    return true;
                }
                parameter = true;
                movable |= c == '*';
                i = endOfName(sent, i);
            } else if (c == '%') {
                if (hasTwoSpellings(sent.substring(i + 1, i + 3), sensitive)) {
                    if (movable || parameter) {
                        return true;
                    }
                    literal = true;
                }
                i += 2;
            }
        }
        return false;
    }

    /** Whether a server also accepts the escape {@code hex} as the bare character or, for a strict route, in upper case. */
    private static boolean hasTwoSpellings(String hex, boolean sensitive) {
        int octet = Integer.parseInt(hex, 16);
        return octet > ' ' && octet < 0x7F && "%#?".indexOf(octet) < 0
                || sensitive && !hex.equals(hex.toUpperCase(Locale.ROOT));
    }

    /** Whether an optional group holds a character as it is that a route has to escape to match it. */
    private static boolean bareInAGroup(String source) {
        int depth = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{' || c == '}') {
                depth += c == '{' ? 1 : -1;
            } else if (c == ':' || c == '*') {
                i = endOfName(source, i);
            } else if (CoveringPath.isEscape(source, i)) {
                i += 2;
            } else {
                if (c == '\\' && i + 1 < source.length()) {
                    c = source.charAt(++i);
                }
                if (depth > 0 && !CoveringPath.sendable(c)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The index of the last character of the parameter name after the ':' or '*' at {@code i}. */
    private static int endOfName(String pattern, int i) {
        int end = i + 1;
        if (end < pattern.length() && pattern.charAt(end) == '"') {
            for (end++; end < pattern.length() && pattern.charAt(end) != '"'; end++) {
                if (pattern.charAt(end) == '\\') {
                    end++;
                }
            }
            return end;
        }
        while (end < pattern.length()
                && (pattern.charAt(end) == '$' || Character.isUnicodeIdentifierPart(pattern.codePointAt(end)))) {
            end += Character.charCount(pattern.codePointAt(end));
        }
        return end - 1;
    }
}
