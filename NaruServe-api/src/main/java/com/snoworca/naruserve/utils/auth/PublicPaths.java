package com.snoworca.naruserve.utils.auth;

import com.snoworca.naruserve.Registration;
import com.snoworca.naruserve.RegistrationKind;
import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.common.UnicodeCase;
import com.snoworca.naruserve.routing.RoutePattern;
import com.snoworca.naruserve.routing.Router;
import com.snoworca.naruserve.routing.RouterPolicy;
import com.snoworca.naruserve.utils.auth.internal.Doctor;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** How the public rules of {@link Auth} read a request: its path as widely as a handler may, and its upgrade shape. */
final class PublicPaths {

    /** Every lenient switch on: a route only this policy matches may or may not be reached under the app's own. */
    private static final RouterPolicy LENIENT =
            RouterPolicy.builder().mergeSlashes(true).ignoreTrailingSlash(true).caseInsensitive(true).build();

    private PublicPaths() {
    }

    /**
     * The path percent-decoded once (as UTF-8), lower-cased, with a backslash read as a slash and repeated slashes
     * merged; null for a dot segment or a bad escape. A path without this form is never public: a wildcard handler
     * gets its captures decoded, and java.io.File splits at a backslash on some platforms.
     */
    // @req SEC-AUTH-006
    // @req SEC-AUTH-020 AC-1; SEC-AUTH-020 AC-2; SEC-AUTH-020 AC-3
    static @Nullable String widePath(String path) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '%') {
                if (i + 2 >= path.length()) {
                    return null;
                }
                int hi = Character.digit(path.charAt(i + 1), 16);
                int lo = Character.digit(path.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) {
                    return null;
                }
                bytes.write(hi << 4 | lo);
                i += 2;
            } else if (c < 0x80) {
                bytes.write(c);
            } else {
                byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                bytes.write(utf8, 0, utf8.length);
            }
        }
        String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray()))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
        return withoutDots(decoded.toLowerCase(Locale.ROOT));
    }

    /** {@code path} with the separators in one form, or null when it holds a dot segment. */
    private static @Nullable String withoutDots(String path) {
        String joined = Auth.canonical(path.replace('\\', '/'));
        for (String segment : joined.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                return null;
            }
        }
        return joined;
    }

    /**
     * {@link #widePath}, then the letters a case-insensitive file system may take for one another in one form: NFKC,
     * full case folding, and no ignorable code points. Null where {@code widePath} is, and for a dot segment that
     * appears only now. Only the protected range uses it, where a wider comparison closes more.
     */
    // @req SEC-AUTH-022 AC-1; SEC-AUTH-022 AC-2; SEC-AUTH-022 AC-3
    static @Nullable String foldedPath(String path) {
        String wide = widePath(path);
        return wide == null || isAscii(wide) ? wide : withoutDots(folded(folded(wide))); // a fold can expose another
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) >= 0x80) {
                return false;
            }
        }
        return true;
    }

    private static String folded(String s) {
        String composed = Normalizer.normalize(s, Normalizer.Form.NFKC);
        StringBuilder kept = new StringBuilder(composed.length());
        for (int i = 0; i < composed.length();) {
            int c = composed.codePointAt(i);
            if (!isIgnorable(c)) {
                kept.appendCodePoint(c);
            }
            i += Character.charCount(c);
        }
        return Normalizer.normalize(UnicodeCase.fold(kept.toString().toUpperCase(Locale.ROOT)), Normalizer.Form.NFKC);
    }

    /** Format characters, and the default-ignorable code points Java does not count among them. */
    private static boolean isIgnorable(int c) {
        return Character.getType(c) == Character.FORMAT || c == 0x034F || c == 0x115F || c == 0x1160 || c == 0x17B4
                || c == 0x17B5 || c >= 0x180B && c <= 0x180F || c == 0x3164 || c == 0xFFA0
                || c >= 0xFE00 && c <= 0xFE0F || c >= 0xE0000 && c <= 0xE0FFF;
    }

    /**
     * A protocol upgrade on any header line: an {@code Upgrade} header, or an {@code upgrade} token in any
     * {@code Connection} line (a WebSocket or an h2c upgrade alike); every line is read, not only the first.
     */
    // @req SEC-AUTH-006
    static boolean isUpgrade(Request req) {
        for (String up : req.headers("Upgrade")) {
            if (!up.trim().isEmpty()) {
                return true;
            }
        }
        for (String token : joined(req, "Connection").split(",")) {
            if (token.trim().equalsIgnoreCase("upgrade")) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when {@code req} is to one of {@code permitted} and the dispatcher takes it to a WebSocket route of
     * {@code app}: any other request with upgrade headers goes on to the HTTP routes, which stay protected. An
     * Upgrade list that names another protocol beside websocket stays protected too. The app's router policy cannot be
     * read here, so the route must match under the strict one, and with it under every policy.
     */
    // @req SEC-AUTH-006
    // @req SEC-AUTH-021 AC-1; SEC-AUTH-021 AC-2; SEC-AUTH-021 AC-3; SEC-AUTH-021 AC-5; SEC-AUTH-021 AC-6
    static boolean opensWebSocket(Request req, List<String> permitted, @Nullable RestApp app) {
        String upgrade = joined(req, "Upgrade");
        if (!permitted.contains(req.path())
                || !Router.isWebSocketUpgrade(req.methodToken(), joined(req, "Connection"), upgrade)) {
            return false;
        }
        for (String token : upgrade.split(",")) {
            if (!token.trim().equalsIgnoreCase("websocket")) {
                return false;
            }
        }
        return app != null && webSocketRoute(app, req.path(), RouterPolicy.strict()) != null;
    }

    /** One WARN for each of {@code permitted} that differs from a WebSocket route only by letter case or slashes. */
    // @req SEC-AUTH-021 AC-6
    static void reportUnopened(RestApp app, List<String> permitted, Doctor d) {
        for (String path : permitted) {
            String near = webSocketRoute(app, path, LENIENT);
            if (near != null && webSocketRoute(app, path, RouterPolicy.strict()) == null) {
                d.warn("permit path", ".permitWebSocket(\"" + path + "\") opens nothing: the WebSocket route " + near
                        + " differs by a slash or letter case, and a permit is exact; write .permitWebSocket(\"" + near
                        + "\")");
            }
        }
    }

    /**
     * The path of a WebSocket route of {@code app} that matches {@code path} under {@code policy}, or null. The path of
     * a WebSocket request is decoded, so its segments are compared as they are; a percent sign left in it may also be
     * the raw path of an HTTP request, so it matches nothing.
     */
    private static @Nullable String webSocketRoute(RestApp app, String path, RouterPolicy policy) {
        if (path.indexOf('%') >= 0) {
            return null;
        }
        List<String> segments = Arrays.asList(path.substring(1).split("/", -1));
        for (Registration r : app.registrations()) {
            String pattern = r.getPath();
            if (r.getKind() == RegistrationKind.WEBSOCKET && pattern != null
                    && RoutePattern.parse(pattern).match(segments, policy) != null) {
                return pattern;
            }
        }
        return null;
    }

    /** The lines of a header as one list value, as the dispatcher joins them. */
    private static String joined(Request req, String name) {
        StringBuilder list = new StringBuilder(); // String.join is API 26
        for (String line : req.headers(name)) {
            list.append(list.length() == 0 ? "" : ", ").append(line);
        }
        return list.toString();
    }
}
