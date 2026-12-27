package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.AppState;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.ServerHandle;
import java.util.concurrent.TimeUnit;

/** The handle {@code listen} returns: the bound address, port and scheme are fixed, state and shutdown are the app's. */
// @req IR-APP-005
// @req FR-DX-013
// @req FR-DX-015
final class BoundServerHandle implements ServerHandle {

    private final RestApp app;
    private final boolean secure;
    private final String address;
    private final int port;

    BoundServerHandle(RestApp app, boolean secure, String address, int port) {
        this.app = app;
        this.secure = secure;
        this.address = address;
        this.port = port;
    }

    @Override
    public int port() {
        return port;
    }

    @Override
    public String address() {
        return address;
    }

    @Override
    public AppState state() {
        return app.state();
    }

    // @req FR-DX-015
    @Override
    public String url() {
        return ServerUrls.of(secure, address, port);
    }

    // @req FR-DX-013
    @Override
    public void shutdown(long timeout, TimeUnit unit) {
        app.shutdown(timeout, unit);
    }
}
