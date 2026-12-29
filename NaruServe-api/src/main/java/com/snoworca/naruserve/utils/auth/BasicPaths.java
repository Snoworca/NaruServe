package com.snoworca.naruserve.utils.auth;

import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.utils.auth.internal.CredentialResolver;
import com.snoworca.naruserve.utils.auth.internal.Origins;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The path prefixes where {@code Authorization: Basic} is a credential ({@code .basicAuth(prefixes)}). A prefix names
 * itself and everything below it, compared in the canonical form of the protected-range check ({@link Auth#widePath}).
 * The auth mount and the admin path below it are never covered, whatever the prefixes say.
 * {@link #accepts(Request)} is the one decision whether a request may use Basic.
 */
// @req IR-APIKEY-006
// @req SEC-APIKEY-012
// @req IR-FLOW-004
// @req SEC-FLOW-019
final class BasicPaths {

    private static final String CHALLENGE = BasicCredentials.SCHEME + " realm=\"NaruServe\", charset=\"UTF-8\"";

    private final List<String> prefixes;
    /** The auth mount; the admin path lies below it. */
    private final List<String> authMount;

    private BasicPaths(List<String> prefixes, List<String> authMount) {
        this.prefixes = Collections.unmodifiableList(prefixes);
        this.authMount = Collections.unmodifiableList(authMount);
    }

    /** True when {@code path} lies at or below a named prefix and outside the auth endpoints. */
    // @req IR-APIKEY-006
    boolean covers(String path) {
        if (prefixes.isEmpty()) {
            return false;
        }
        String wide = PublicPaths.widePath(path);
        return wide != null && underAny(wide, prefixes) && !underAny(wide, authMount);
    }

    /** True when Basic is a credential of {@code req}: a covered path, and no protocol upgrade. */
    // @req SEC-APIKEY-012
    boolean accepts(Request req) {
        return !prefixes.isEmpty() && !PublicPaths.isUpgrade(req) && covers(req.baseUrl() + req.path());
    }

    /**
     * The {@code WWW-Authenticate} value of a 401 to {@code req}: {@code others}, after the Basic challenge where Basic
     * is accepted. Elsewhere a Basic challenge would open the browser's password prompt in the pages of the app.
     */
    // @req IR-FLOW-004
    String challenge(Request req, String others) {
        return accepts(req) ? CHALLENGE + ", " + others : others;
    }

    /** True when {@code req} carries a Basic credential that counts: its one {@code Authorization}, where accepted. */
    // @req SEC-APIKEY-012
    boolean reads(Request req) {
        List<String> authorization = req.headers("Authorization");
        return authorization.size() == 1 && ApiKeyCredentials.isScheme(authorization.get(0), BasicCredentials.SCHEME)
                && accepts(req);
    }

    /**
     * Verifies a Basic credential where {@link #reads} finds one and leaves every other request to {@code keys}, which
     * ignores a Basic header.
     */
    // @req SEC-APIKEY-012
    // @req SEC-APIKEY-013
    CredentialResolver inFrontOf(ApiKeyCredentials keys) {
        if (prefixes.isEmpty()) {
            return keys;
        }
        return req -> {
            if (!reads(req)) {
                return keys.resolve(req);
            }
            req.attribute(Auth.KEY_REQUEST, Boolean.TRUE);
            return keys.verifyBasic(req, req.headers("Authorization").get(0));
        };
    }

    /**
     * Why a write authenticated by Basic is refused with {@code csrf_failed}, or null when it is not, so also for every
     * request that {@link #reads} no Basic. Browsers resend Basic credentials by themselves, so a present
     * {@code Origin} must be the request's own or a trusted one; ordinary clients send none and pass.
     */
    // @req SEC-FLOW-019
    @Nullable String originRefusal(Request req, Set<String> trustedOrigins) {
        String foreign = Auth.isSafeMethod(req) || !reads(req) ? null : Origins.foreign(req, trustedOrigins);
        return foreign == null ? null : "the Origin " + foreign + " is not trusted for a write with Basic credentials; "
                + "add it with .trustedOrigins(...)";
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
            String wide = PublicPaths.widePath(path);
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

        /** The paths of a setting without {@link #problems}. */
        BasicPaths paths(String mountPath) {
            List<String> named = new ArrayList<>();
            for (String prefix : given) {
                if (prefix != null) {
                    named.add(prefix);
                }
            }
            return new BasicPaths(wide(named), wide(Collections.singletonList(mountPath)));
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
            if (PublicPaths.widePath(prefix) == null) {
                return SETTER + " prefixes must not hold a . or .. segment: " + shown;
            }
            return null;
        }

        private static @Nullable String rangeProblem(String prefix, String mountPath, List<String> permitPrefixes,
                List<String> protectOnly) {
            String shown = Auth.Builder.quote(prefix);
            List<String> own = wide(Collections.singletonList(prefix));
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
