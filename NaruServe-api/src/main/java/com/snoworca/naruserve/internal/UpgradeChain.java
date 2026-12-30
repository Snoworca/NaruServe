package com.snoworca.naruserve.internal;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What {@link HttpExecution} does differently for a WebSocket upgrade. The middleware layers are those of HTTP;
 * routes, static mounts and error middleware stay out, the captures of the matched {@code ws} route are readable in
 * every layer, and the end of the stack is the upgrade.
 */
// @req SEC-WS-001 AC-3 AC-5 AC-6
final class UpgradeChain {

    /** Answers a failure of the chain. */
    interface Failure {
        void handle(Throwable error);
    }

    /** The JSON error path, not the common HTTP one. */
    final Failure failure;
    /** Whether the end of the stack was reached and the parameter callbacks of the route started. */
    boolean routeReached;
    /** Whether everything before the upgrade continued. */
    boolean complete;
    private Map<String, Object> route;
    private boolean overlaid;

    UpgradeChain(Map<String, Object> route, Failure failure) {
        this.route = route;
        this.failure = failure;
    }

    /** The parameters of a layer: its captures over those of the route. */
    Map<String, Object> params(Map<String, Object> captured) {
        overlaid = !captured.isEmpty();
        Map<String, Object> params = new LinkedHashMap<>(route);
        params.putAll(captured);
        return params;
    }

    /** After a layer: its captures go; what a layer without captures changed stays for the rest and the handler. */
    void settle(DefaultRequest request) {
        if (overlaid) {
            request.applyView(request.view().withParams(route));
            overlaid = false;
        } else {
            route = request.pathParams();
        }
    }
}
