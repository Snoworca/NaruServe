package com.snoworca.naruserve.spi;

/**
 * Thrown by {@link HttpAdapter#bind(ServerSettings, ExchangeHandler)} when the adapter instance is already bound. The
 * core then leaves the adapter alone, because stopping it would stop the app that is bound to it.
 */
// @req FR-DX-016
public class AdapterInUseException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public AdapterInUseException(String message) {
        super(message);
    }
}
