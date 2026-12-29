package com.snoworca.naruserve.internal;

/**
 * Tells whether a prefix that must be escaped to match can be cut in one way only. Characters such as '|' and a needlessly
 * escaped '@' arrive bare or escaped, and a route can be written either way, so where they decide what a value holds, a check and a route could
 * read different values.
 */
// @req SEC-ROUTE-001 AC-16
final class SentPrefix {

    private SentPrefix() {
    }

    /**
     * Whether the values of {@code source}, whose {@link CoveringPath.Form#SENT} pattern is {@code sent}, are the same
     * for every spelling. {@code list}: the prefix has alternatives.
     */
    static boolean isCutInOneWay(String source, String sent, boolean list) {
        return !twoSpellingsAtAValue(sent, list) && !bareInAGroup(source);
    }

    /** Whether a literal with two spellings is optional, follows a wildcard or shares its segment with a parameter. */
    private static boolean twoSpellingsAtAValue(String sent, boolean list) {
        int depth = 0;
        boolean wildcard = false;
        boolean parameter = false;
        boolean literal = false;
        for (int i = 0; i < sent.length(); i++) {
            char c = sent.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '/') {
                parameter = false;
                literal = false;
            } else if (c == '{' || c == '}') {
                depth += c == '{' ? 1 : -1;
            } else if (c == ':' || c == '*') {
                parameter = true;
                wildcard |= c == '*';
                i = endOfName(sent, i);
            } else if (c == '%') {
                int octet = Integer.parseInt(sent.substring(i + 1, i + 3), 16);
                if (CoveringPath.isSentBare(octet) || CoveringPath.sendable(octet)) {
                    if (list || depth > 0 || wildcard) {
                        return true;
                    }
                    literal = true;
                }
                i += 2;
            }
            if (literal && parameter) {
                return true;
            }
        }
        return false;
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
