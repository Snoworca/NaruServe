package com.snoworca.naruserve;

/**
 * Thrown by {@link RestApp#listen(int)} when another app uses or has used the {@code HttpAdapter} instance. An adapter
 * throws it from {@code bind} when it is already bound; the core then leaves the adapter alone, because stopping it
 * would stop the app that is bound to it.
 */
// @req FR-DX-016
public class AdapterInUseException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public AdapterInUseException(String message) {
        super(message);
    }
}
