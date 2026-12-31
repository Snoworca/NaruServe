package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.common.UnicodeCase;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The one form a request path has after a handler or file system resolved it: segments split at every raw or encoded
 * separator, decoded once, composed to NFC, without empty and dot segments. Each segment keeps the client's spelling
 * for the request view. Routes never use it.
 */
// @req SEC-ROUTE-001 AC-1 AC-5 AC-7
final class CoveringPath {

    private static final String HEX = "0123456789ABCDEF";
    /** The decoded segments, each after a '/'; a trailing separator of the path leaves an empty last segment. */
    final String text;
    /** The path as sent, which a route reads. */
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
    private @Nullable String escaped;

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
        this.sent = path;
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
            if (!sendable(c) // also a bare '|', which a route can write as %7C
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
        return comparable(captures).equals(comparable(others));
    }

    private static Map<String, Object> comparable(Map<String, Object> captures) {
        Map<String, Object> all = new HashMap<>();
        for (Map.Entry<String, Object> e : captures.entrySet()) {
            all.put(compose(e.getKey()), comparable(e.getValue()));
        }
        return all;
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

    /** {@link #sent} with the characters escaped that some clients send as they are; the same string without any. */
    // @req SEC-ROUTE-001 AC-15
    String escaped() {
        String s = escaped;
        for (int i = 0; s == null && i < sent.length(); i++) {
            if (isSentBare(sent.charAt(i))) {
                StringBuilder out = new StringBuilder(sent.length() + 16).append(sent, 0, i);
                for (int j = i; j < sent.length(); j++) {
                    char c = sent.charAt(j);
                    if (isSentBare(c)) {
                        escape(c, out);
                    } else {
                        out.append(c);
                    }
                }
                s = out.toString();
            }
        }
        escaped = s == null ? sent : s;
        return escaped;
    }

    /** The escapes of the characters that some clients send as they are. */
    // @req SEC-ROUTE-002 AC-11
    static Set<String> sentBare() {
        Set<String> escapes = new HashSet<>();
        for (int c = 0; c < 0x7F; c++) {
            if (isSentBare(c)) {
                StringBuilder escape = new StringBuilder();
                escape(c, escape);
                escapes.add(escape.toString());
            }
        }
        return escapes;
    }

    private static void escape(int octet, StringBuilder out) {
        out.append('%').append(HEX.charAt(octet >> 4 & 0xF)).append(HEX.charAt(octet & 0xF));
    }

    /** Whether the character can stand in a path unescaped (RFC 3986). */
    static boolean sendable(int c) {
        return c > ' ' && c < 0x7F && "\"<>[]^`{|}?#%\\".indexOf(c) < 0;
    }

    /** Whether some clients send the character as it is, and servers accept it, although RFC 3986 wants it escaped. */
    private static boolean isSentBare(int c) {
        return c > ' ' && c < 0x7F && !sendable(c) && "%#?\\".indexOf(c) < 0;
    }

    static boolean isEscape(String s, int i) {
        return i + 2 < s.length() && s.charAt(i) == '%' && Character.digit(s.charAt(i + 1), 16) >= 0
                && Character.digit(s.charAt(i + 2), 16) >= 0;
    }

    /** One strict decoding; a segment that cannot be decoded names no resource and stays as it is. */
    private static String decode(String segment) {
        String decoded = PercentDecoder.decode(segment, false);
        return decoded == null ? segment : decoded;
    }

    private static String compose(String s) {
        return ascii(s) ? s : Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    /** The form that {@link #pattern} gives the literal text of a prefix, for the text it is compared with. */
    enum Form {
        /** For {@link #text}: escapes decoded and taken literally, encoded separators as '/'. */
        DECODED,
        /** For {@link #folded()}: decoded, with the letter case folded. */
        FOLDED,
        /**
         * For {@link #sent}: what cannot stand in a path escaped, as a client must send it and a route must write it. The
         * escapes of the prefix stay, so that it matches what a route written alike matches.
         */
        SENT,
        /** As {@link #SENT}, but without the needless escapes of the prefix. */
        PLAIN;

        private boolean isSent() {
            return this == SENT || this == PLAIN;
        }

        private String of(String text) {
            return this == FOLDED ? UnicodeCase.fold(text) : text;
        }
    }

    /** A string path pattern with its literal text in {@code form}. Parameter names stay. */
    // @req SEC-ROUTE-001 AC-2
    static String pattern(String source, Form form) {
        StringBuilder out = new StringBuilder();
        boolean quoted = false;
        boolean name = false;
        boolean marker = false; // only a quote right after ':' or '*' opens a name
        for (int i = 0; i < source.length();) {
            int c = source.codePointAt(i);
            boolean afterName = name;
            name = !quoted && (c == ':' || c == '*' || name && (c == '$' || Character.isUnicodeIdentifierPart(c)));
            if (c == '\\' && i + 1 < source.length()) {
                int escaped = source.codePointAt(i + 1);
                if (form.isSent() && !quoted) {
                    sent(escaped, out);
                } else {
                    out.append('\\').append(quoted ? text(escaped) : form.of(text(escaped)));
                }
                i += 1 + Character.charCount(escaped);
            } else if (c == '%' && !quoted) {
                int end = i;
                while (isEscape(source, end)) {
                    end += 3;
                }
                String decoded = end == i ? null : PercentDecoder.decode(source.substring(i, end), false);
                if (decoded == null) {
                    end = i + 1;
                    decoded = "%";
                }
                if (form == Form.PLAIN) {
                    for (int j = 0; j < decoded.length(); j += Character.charCount(decoded.codePointAt(j))) {
                        sent(decoded.codePointAt(j), out);
                    }
                } else if (form == Form.SENT) {
                    out.append(end == i + 1 ? "%25" : source.substring(i, end));
                } else {
                    literal(form.of(compose(decoded)), afterName, out);
                }
                i = end;
            } else {
                boolean quote = c == '"' && (quoted || marker);
                quoted ^= quote;
                if (quoted || quote || name || "/{}".indexOf(c) >= 0) {
                    out.appendCodePoint(c);
                } else if (form.isSent()) {
                    sent(c, out);
                } else {
                    out.append(c == '"' ? "\\" : "").append(form.of(text(c)));
                }
                i += Character.charCount(c);
            }
            marker = !quoted && (c == ':' || c == '*');
        }
        return form.isSent() ? out.toString() : compose(out.toString());
    }

    private static String text(int codePoint) {
        return new String(Character.toChars(codePoint));
    }

    /** Writes one literal character as a client must send it. */
    // @req SEC-ROUTE-001 AC-15
    private static void sent(int c, StringBuilder out) {
        if (c == '/') {
            out.append('/');
        } else if (sendable(c)) {
            out.append('\\').append((char) c);
        } else {
            for (byte octet : text(c).getBytes(StandardCharsets.UTF_8)) {
                escape(octet, out);
            }
        }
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
