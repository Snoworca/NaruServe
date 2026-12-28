package com.snoworca.naruserve;

/**
 * Hears how far a body transfer has come, for {@link Response#onProgress} and {@link Request#onProgress}. It runs on
 * the thread that copies the body, so a slow listener slows the transfer down.
 * Kotlin: {@code res.onProgress { transferred, total -> ... }}. Express has no counterpart; apps there count the
 * {@code data} events of the stream.
 */
// @req IR-HTTP-018
@FunctionalInterface
public interface ProgressListener {

    /**
     * {@code transferred} body bytes were handed to or taken from the HTTP engine so far; it buffers, so the peer may
     * have received fewer. {@code total} is -1 when the length is unknown. An exception is logged and the transfer
     * goes on.
     */
    void onProgress(long transferred, long total) throws Exception;
}
