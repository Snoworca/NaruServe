package com.snoworca.naruserve.utils.auth;

import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.utils.auth.internal.Base64Url;
import com.snoworca.naruserve.utils.auth.internal.CredentialResolver;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The path prefixes where {@code Authorization: Basic} is a credential ({@code .basicAuth(prefixes)}). A prefix names
 * itself and everything below it, compared in the canonical form of the protected-range check ({@link Auth#widePath}).
 * The auth mount and the admin path below it are never covered, whatever the prefixes say.
 * {@link #accepts(Request)} is the one decision whether a request may use Basic.
 */
// @req IR-APIKEY-006
// @req SEC-APIKEY-012
final class BasicPaths {

    private final List<String> prefixes;
    private final List<String> authPaths;

    private BasicPaths(List<String> prefixes, List<String> authPaths) {
        this.prefixes = Collections.unmodifiableList(prefixes);
        this.authPaths = Collections.unmodifiableList(authPaths);
    }

    /** True when {@code path} lies at or below a named prefix and outside the auth endpoints. */
    // @req IR-APIKEY-006
    boolean covers(String path) {
        if (prefixes.isEmpty()) {
            return false;
        }
        String wide = Auth.widePath(path);
        return wide != null && underAny(wide, prefixes) && !underAny(wide, authPaths);
    }

    /** True when Basic is a credential of {@code req}: a covered path, and no protocol upgrade. */
    // @req SEC-APIKEY-012
    boolean accepts(Request req) {
        return !prefixes.isEmpty() && !Auth.isUpgrade(req) && covers(req.baseUrl() + req.path());
    }

    /**
     * Reads a Basic credential where {@link #accepts} says so and leaves every other request to {@code keys}, which
     * ignores a Basic header. The password goes through the API key procedure as a key of {@code keyScheme}.
     */
    // @req SEC-APIKEY-012
    CredentialResolver inFrontOf(ApiKeyCredentials keys, String keyScheme) {
        if (prefixes.isEmpty()) {
            return keys;
        }
        return req -> {
            List<String> authorization = req.headers("Authorization");
            if (authorization.size() != 1 || !ApiKeyCredentials.isScheme(authorization.get(0), "Basic")
                    || !accepts(req)) {
                return keys.resolve(req);
            }
            req.attribute(Auth.KEY_REQUEST, Boolean.TRUE);
            return keys.verifyHeader(req, keyScheme + " " + password(authorization.get(0)));
        };
    }

    /** The text after the first colon of the decoded value; "" (never a key) without a colon or a decodable value. */
    // @req SEC-APIKEY-012
    private static String password(String header) {
        String value = header.trim().substring("Basic".length()).trim();
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '=') {
            end--;
        }
        String userAndPassword;
        try {
            // java.util.Base64 is absent on API 21; the two alphabets differ in two characters and the padding
            userAndPassword = new String(Base64Url.decode(value.substring(0, end).replace('+', '-').replace('/', '_')),
                    StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return "";
        }
        int colon = userAndPassword.indexOf(':');
        return colon < 0 ? "" : userAndPassword.substring(colon + 1);
    }

    private static boolean underAny(String path, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (Auth.underPrefix(path, prefix)) {
                return true;
            }
        }
        return false;
    }

    /** The canonical forms of {@code paths}; one without a canonical form was refused by its own setter. */
    private static List<String> wide(List<String> paths) {
        List<String> out = new ArrayList<>();
        for (String path : paths) {
            String wide = Auth.widePath(path);
            if (wide != null) {
                out.add(wide);
            }
        }
        return out;
    }

    /** What the builder collects: the prefixes as given, judged as a whole in {@code build()}. */
    // @req IR-APIKEY-006
    static final class Setting {

        private static final String SETTER = ".basicAuth";

        private final List<@Nullable String> given = new ArrayList<>();
        private boolean emptyCall;

        /** Adds the prefixes of one {@code basicAuth} call; throws nothing. */
        void add(String @Nullable [] prefixes) {
            if (prefixes == null) {
                given.add(null);
                return;
            }
            emptyCall |= prefixes.length == 0;
            Collections.addAll(given, prefixes);
        }

        /** The paths of a setting without {@link #problems}. {@code authPaths}: the auth mount and the admin path. */
        BasicPaths paths(List<String> authPaths) {
            List<String> named = new ArrayList<>();
            for (String prefix : given) {
                if (prefix != null) {
                    named.add(prefix);
                }
            }
            return new BasicPaths(wide(named), wide(authPaths));
        }

        /**
         * Every violation of the setting. {@code permitPrefixes} open exactly the paths they spell, so a prefix is
         * compared with them as written; {@code protectOnly} is compared in canonical form, as the range check does.
         */
        List<String> problems(boolean apiKeys, String mountPath, List<String> permitPrefixes,
                List<String> protectOnly) {
            List<String> out = new ArrayList<>();
            if (emptyCall) {
                out.add(SETTER + "() names no path; pass at least one prefix such as \"/dav\"");
            }
            if (!apiKeys && !given.isEmpty()) {
                out.add(SETTER + " verifies the password as an API key; build with .apiKeys(store) as well");
            }
            for (String prefix : given) {
                String problem = formProblem(prefix);
                if (problem == null && prefix != null) {
                    problem = rangeProblem(prefix, mountPath, permitPrefixes, protectOnly);
                }
                if (problem != null) {
                    out.add(problem);
                }
            }
            return out;
        }

        private static @Nullable String formProblem(@Nullable String prefix) {
            if (prefix == null) {
                return SETTER + " got a null prefix";
            }
            String shown = Auth.Builder.quote(prefix);
            for (int i = 0; i < prefix.length(); i++) {
                char c = prefix.charAt(i);
                if (c < 0x21 || c > 0x7e) {
                    return SETTER + " prefixes must be ASCII without spaces: " + shown;
                }
            }
            if (!prefix.startsWith("/")) {
                return SETTER + " prefixes start with /: " + shown;
            }
            if (prefix.indexOf('?') >= 0 || prefix.indexOf('#') >= 0) {
                return SETTER + " prefixes have no query or fragment: " + shown;
            }
            if (prefix.indexOf('%') >= 0) {
                return SETTER + " prefixes must not hold a %XX escape; write the plain character: " + shown;
            }
            if (Auth.widePath(prefix) == null) {
                return SETTER + " prefixes must not hold a . or .. segment: " + shown;
            }
            return null;
        }

        private static @Nullable String rangeProblem(String prefix, String mountPath, List<String> permitPrefixes,
                List<String> protectOnly) {
            String shown = Auth.Builder.quote(prefix);
            List<String> own = wide(Collections.singletonList(prefix));
            // the admin path lies below the mount path, except under the mount "/", which covers every path
            if (underAny(own.get(0), wide(Collections.singletonList(mountPath)))) {
                return SETTER + "(" + shown + ") lies in the auth mount path " + mountPath + ", whose endpoints never "
                        + "accept Basic; name a path outside it";
            }
            if (underAny(Auth.Builder.trimSlash(prefix), permitPrefixes)) {
                return SETTER + "(" + shown + ") names only public paths, because .permitPrefix opens all of them";
            }
            List<String> range = wide(protectOnly);
            if (!range.isEmpty() && !underAny(own.get(0), range) && !coversAny(own, range)) {
                return SETTER + "(" + shown + ") names only public paths, because it lies outside every .protectOnly "
                        + "prefix";
            }
            return null;
        }

        private static boolean coversAny(List<String> own, List<String> range) {
            for (String path : range) {
                if (underAny(path, own)) {
                    return true;
                }
            }
            return false;
        }
    }
}
