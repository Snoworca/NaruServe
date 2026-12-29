package com.snoworca.naruserve.utils.auth;

import com.snoworca.naruserve.Logger;
import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.Response;
import com.snoworca.naruserve.utils.auth.internal.Doctor;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The warnings about API key requests that no scope guard judges. Only {@code auth.require} and {@code auth.check} look
 * at the scopes of a key; on a route without one the key acts with every right of its owner. Core does not tell which
 * guards a route has, so start can only report an app without any, and a single route is found when a key uses it.
 */
// @req OPS-APIKEY-002
final class KeyScopeWarnings {

    /** The request attribute a guard sets that judged the scopes of the principal. */
    private static final String JUDGED = "naru.auth.scopeJudged";
    private static final String CONSEQUENCE = "a key acts there with every right of its owner, whatever its scopes "
            + "say; add auth.require(scope) to each route that keys may reach";

    private final AtomicLong warnedAt = new AtomicLong(Long.MIN_VALUE);
    private volatile boolean guardMade;

    /** A scope guard was created. */
    void guardMade() {
        guardMade = true;
    }

    /** A scope guard runs for {@code req}. */
    static void judged(Request req) {
        req.attribute(JUDGED, Boolean.TRUE);
    }

    /** The start check of an app with API keys on and at least one protected route. */
    // @req OPS-APIKEY-002 AC-1
    void start(Doctor d) {
        if (!guardMade) {
            d.warn("API key scopes", ".apiKeys is on, but no route has a scope guard; " + CONSEQUENCE);
        }
    }

    /** After the routes ran for a request of key {@code keyId}: one WARN a minute when it was answered unjudged. */
    // @req OPS-APIKEY-002 AC-2
    void answered(Request req, Response res, String keyId, long now, Logger logger) {
        if (!res.isCommitted() || req.attributeAs(JUDGED, Boolean.class) != null) {
            return;
        }
        long last = warnedAt.get();
        if ((last == Long.MIN_VALUE || now - last >= 60_000L || now < last) && warnedAt.compareAndSet(last, now)) {
            logger.warn("auth: no scope guard judged the request " + req.methodToken() + " " + req.path()
                    + " of API key " + keyId + "; " + CONSEQUENCE + " (logged at most once a minute)");
        }
    }
}
