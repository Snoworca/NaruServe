package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.common.UnicodeCase;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The one form a request path has after a handler or file system resolved it: segments split at every raw or encoded
 * separator, decoded once, composed to NFC, without empty and dot segments. Each segment keeps the client's spelling
 * for the request view. Routes never use it.
 */
// @req SEC-ROUTE-001 AC-1 AC-5 AC-7
final class CoveringPath {

    /** The decoded segments, each after a '/'; a trailing separator of the path leaves an empty last segment. */
    final String text;
    /**
     * The path as sent, with only those escapes decoded without which a character cannot be sent at all, such as Hangul
     * or a space. Everything else, separators included, stays as a route reads it.
     */
    // @req SEC-ROUTE-001 AC-15
    final String sent;
    /** Whether the path holds a {@code ..} segment. */
    final boolean parent;
    /**
     * Whether the path is divided into other segments than its slashes say, by an encoded slash, a backslash or a
     * {@code .} segment, so that a route can capture other values than {@link #text} gives.
     */
    final boolean redivided;
    /** Whether {@link #text} holds ASCII only, whose letter case every matcher folds alike. */
    final boolean ascii;
    private final List<String> raw = new ArrayList<>();

    CoveringPath(String path) {
        List<String> decoded = new ArrayList<>();
        boolean parents = false;
        boolean divided = false;
        boolean trailing = false;
        int start = 0;
        for (int i = 0; i <= path.length();) {
            int separator = i == path.length() ? 1 : separator(path, i);
            if (separator == 0) {
                i++;
                continue;
            }
            String spelled = path.substring(start, i);
            String segment = decode(spelled);
            divided |= segment.equals(".") || separator == 3 || i < path.length() && path.charAt(i) == '\\';
            trailing = segment.isEmpty() || segment.equals(".") || segment.equals("..");
            if (!trailing) {
                raw.add(spelled);
                decoded.add(segment);
            } else if (segment.equals("..")) {
                parents = true;
                if (!raw.isEmpty()) {
                    raw.remove(raw.size() - 1);
                    decoded.remove(decoded.size() - 1);
                }
            }
            i += separator;
            start = i;
        }
        if (trailing) {
            raw.add("");
            decoded.add("");
        }
        this.text = compose(join(decoded, 0, decoded.size()));
        this.sent = sent(path);
        this.parent = parents;
        this.redivided = divided;
        this.ascii = ascii(text);
    }

    /** {@link #text} with the letter case folded as the retained router and the {@code ws} routes compare it. */
    String folded() {
        return UnicodeCase.fold(text);
    }

    private static boolean ascii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 0x7E) {
                return false;
            }
        }
        return true;
    }

    /** Whether a letter outside ASCII in {@code literal} equals an ASCII one, so that it can match an ordinary path. */
    static boolean foldsToAscii(String literal) {
        for (int i = 0; i < literal.length(); i++) {
            char c = literal.charAt(i);
            if (c > 0x7E && Character.toLowerCase(Character.toUpperCase(c)) <= 0x7E) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code path} can differ from its covering form; false for every ordinary path. */
    static boolean differs(String path) {
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '%' || c == '\\' || c > 0x7E
                    || c == '/' && i + 1 < path.length() && (path.charAt(i + 1) == '/' || path.charAt(i + 1) == '.')) {
                return true;
            }
        }
        return false;
    }

    /** The client's spelling of what a match of {@code matched}, a prefix of {@link #text} or {@link #sent}, consumed. */
    String consumed(String matched) {
        String joined = join(raw, 0, segments(matched));
        return joined.endsWith("/") ? joined.substring(0, joined.length() - 1) : joined;
    }

    /** The client's spelling of the rest, starting with '/'. */
    String rest(String matched) {
        String joined = join(raw, segments(matched), raw.size());
        return joined.isEmpty() ? "/" : joined;
    }

    /** Whether {@code other}, the rest another comparison left, names the same segments as {@code rest}. */
    static boolean sameRest(String rest, String other) {
        return rest.equals(other) || new CoveringPath(rest).text.equals(new CoveringPath(other).text);
    }

    /** Whether two matches captured the same values, whatever their letter case and Unicode composition. */
    // @req SEC-ROUTE-001 AC-9
    static boolean sameCaptures(Map<String, Object> captures, Map<String, Object> others) {
        if (captures.equals(others)) {
            return true;
        }
        if (!captures.keySet().equals(others.keySet())) {
            return false;
        }
        for (Map.Entry<String, Object> e : captures.entrySet()) {
            if (!comparable(e.getValue()).equals(comparable(others.get(e.getKey())))) {
                return false;
            }
        }
        return true;
    }

    private static Object comparable(@Nullable Object value) {
        if (value instanceof List<?>) {
            List<Object> all = new ArrayList<>();
            for (Object item : (List<?>) value) {
                all.add(comparable(item));
            }
            return all;
        }
        return UnicodeCase.fold(compose(String.valueOf(value)));
    }

    private int segments(String matched) {
        int n = 0;
        for (int i = 1; i < matched.length(); i++) {
            if (matched.charAt(i - 1) == '/' && matched.charAt(i) != '/') {
                n++;
            }
        }
        return Math.min(n, raw.size()); // fewer are left where a dot segment was dropped; such a path is refused
    }

    private static String join(List<String> segments, int from, int to) {
        StringBuilder joined = new StringBuilder();
        for (int i = from; i < to; i++) {
            joined.append('/').append(segments.get(i));
        }
        return joined.toString();
    }

    /** The length of the separator at {@code i}: '/', a backslash or either one percent-encoded; 0 for none. */
    private static int separator(String path, int i) {
        char c = path.charAt(i);
        if (c == '/' || c == '\\') {
            return 1;
        }
        return path.regionMatches(true, i, "%2F", 0, 3) || path.regionMatches(true, i, "%5C", 0, 3) ? 3 : 0;
    }

    private static String sent(String path) {
        StringBuilder out = new StringBuilder(path.length());
        for (int i = 0; i < path.length();) {
            int end = i;
            while (end + 2 < path.length() && path.charAt(end) == '%' && !sendable(octet(path, end))) {
                end += 3;
            }
            String decoded = end == i ? null : PercentDecoder.decode(path.substring(i, end), false);
            end = Math.max(end, i + 1);
            if (decoded == null) {
                out.append(path, i, end);
            } else {
                out.append(decoded);
            }
            i = end;
        }
        return out.toString();
    }

    /** The octet of the escape at {@code i}, or '%', which stays escaped, when it is malformed. */
    private static int octet(String path, int i) {
        int high = Character.digit(path.charAt(i + 1), 16);
        int low = Character.digit(path.charAt(i + 2), 16);
        return high < 0 || low < 0 ? '%' : high * 16 + low;
    }

    /** Whether the character can stand in a path unescaped (RFC 3986), or means something else once decoded. */
    private static boolean sendable(int octet) {
        return octet > ' ' && octet < 0x7F && "\"<>[]^`{|}?#".indexOf(octet) < 0;
    }

    /** One strict decoding; a segment that cannot be decoded names no resource and stays as it is. */
    private static String decode(String segment) {
        String decoded = PercentDecoder.decode(segment, false);
        return decoded == null ? segment : decoded;
    }

    private static String compose(String s) {
        return ascii(s) ? s : Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    /**
     * A string path pattern with its literal text in the same form: escapes decoded and taken literally, encoded
     * separators as '/'. With {@code fold} the letter case of the literal text is folded too. Parameter names stay.
     */
    // @req SEC-ROUTE-001 AC-2
    static String pattern(String source, boolean fold) {
        StringBuilder out = new StringBuilder();
        boolean quoted = false;
        boolean name = false;
        for (int i = 0; i < source.length();) {
            int c = source.codePointAt(i);
            boolean afterName = name;
            name = !quoted && (c == ':' || c == '*' || name && (c == '$' || Character.isUnicodeIdentifierPart(c)));
            if (c == '\\' && i + 1 < source.length()) {
                int escaped = source.codePointAt(i + 1);
                out.append('\\').append(fold && !quoted ? fold(escaped) : text(escaped));
                i += 1 + Character.charCount(escaped);
            } else if (c == '%' && !quoted) {
                int end = i;
                while (end + 2 < source.length() && source.charAt(end) == '%') {
                    end += 3;
                }
                String decoded = end == i ? null : PercentDecoder.decode(source.substring(i, end), false);
                if (decoded == null) {
                    end = i + 1;
                    out.append('%');
                } else {
                    String text = compose(decoded);
                    literal(fold ? UnicodeCase.fold(text) : text, afterName, out);
                }
                i = end;
            } else {
                quoted ^= c == '"';
                out.append(fold && !quoted && !name ? fold(c) : text(c));
                i += Character.charCount(c);
            }
        }
        return compose(out.toString());
    }

    private static String text(int codePoint) {
        return new String(Character.toChars(codePoint));
    }

    private static String fold(int codePoint) {
        return UnicodeCase.fold(text(codePoint));
    }

    /** The {@link #pattern} for {@link #sent}, which holds a percent sign only as {@code %25}. */
    // @req SEC-ROUTE-001 AC-15
    static String sentPattern(String pattern) {
        StringBuilder out = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            quoted ^= c == '"';
            out.append(c);
            if (c == '\\' && i + 1 < pattern.length()) {
                c = pattern.charAt(++i);
                out.append(c);
            }
            if (c == '%' && !quoted) {
                out.append("25");
            }
        }
        return out.toString();
    }

    /** Escapes {@code text}; a mark that follows a letter stays bare, so that both can be composed. */
    private static void literal(String text, boolean afterName, StringBuilder out) {
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (c == '/' || c == '\\') {
                out.append('/');
            } else {
                if (c <= 0x7E || afterName && i == Character.charCount(c)) {
                    out.append('\\');
                }
                out.appendCodePoint(c);
            }
        }
    }
}
