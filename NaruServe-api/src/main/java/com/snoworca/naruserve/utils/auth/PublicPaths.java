package com.snoworca.naruserve.utils.auth;

import com.snoworca.naruserve.Registration;
import com.snoworca.naruserve.RegistrationKind;
import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.routing.RoutePattern;
import com.snoworca.naruserve.routing.Router;
import com.snoworca.naruserve.routing.RouterPolicy;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** How the public rules of {@link Auth} read a request: its path as widely as a handler may, and its upgrade shape. */
final class PublicPaths {

    /** Every lenient switch on, so a route the app's own policy could match is found. */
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
        String wide = Auth.canonical(decoded.toLowerCase(Locale.ROOT).replace('\\', '/'));
        for (String segment : wide.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                return null;
            }
        }
        return wide;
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
     * Upgrade list that names another protocol beside websocket stays protected too.
     */
    // @req SEC-AUTH-006
    // @req SEC-AUTH-021 AC-1; SEC-AUTH-021 AC-2; SEC-AUTH-021 AC-3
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
        return app != null && hasWebSocketRoute(app, req.path());
    }

    /** {@code path} is the decoded path of a WebSocket request, so its segments are compared as they are. */
    private static boolean hasWebSocketRoute(RestApp app, String path) {
        List<String> segments = Arrays.asList(path.substring(1).split("/", -1));
        for (Registration r : app.registrations()) {
            String pattern = r.getPath();
            if (r.getKind() == RegistrationKind.WEBSOCKET && pattern != null
                    && RoutePattern.parse(pattern).match(segments, LENIENT) != null) {
                return true;
            }
        }
        return false;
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
