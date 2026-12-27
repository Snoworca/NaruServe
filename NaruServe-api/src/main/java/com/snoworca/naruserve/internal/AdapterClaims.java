package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.spi.HttpAdapter;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * The adapters that an app is binding or serving with, by identity. Stopping an adapter stops the server of whichever
 * app is bound to it, so an app that finds its adapter claimed must fail before it touches the adapter.
 */
// @req FR-DX-016
final class AdapterClaims {

    private static final Set<HttpAdapter> CLAIMED =
            Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

    private AdapterClaims() {
    }

    /** Takes {@code adapter} for one app until {@link #release}; {@link IllegalStateException} when it is taken. */
    static void claim(HttpAdapter adapter) {
        if (!CLAIMED.add(adapter)) {
            throw new IllegalStateException("this HttpAdapter already serves another app; one adapter serves one app");
        }
    }

    /** Gives {@code adapter} back; only the app that claimed it may call this. */
    static void release(HttpAdapter adapter) {
        CLAIMED.remove(adapter);
    }
}
