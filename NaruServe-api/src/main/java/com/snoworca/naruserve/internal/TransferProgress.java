package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.ProgressListener;
import java.util.concurrent.TimeUnit;

/**
 * Calls the progress listener of one transfer on the transferring thread, between its start and end at most once per
 * 200 ms. What the listener throws is logged once and never reaches the transfer.
 */
// @req FR-HTTP-040
// @req FR-HTTP-041
final class TransferProgress {

    private static final long INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(200);

    private final ProgressListener listener;
    private final long total;
    private final TransferTime time;
    private final SafeLogger log;
    private long calledAt;
    private boolean failed;

    /** {@code total} is the body length, or -1 when unknown. */
    TransferProgress(ProgressListener listener, long total, TransferTime time, SafeLogger log) {
        this.listener = listener;
        this.total = total;
        this.time = time;
        this.log = log;
        this.calledAt = time.nanoTime();
    }

    /** A chunk passed: calls the listener when the interval is over. */
    void advanced(long transferred) {
        if (time.nanoTime() - calledAt >= INTERVAL_NANOS) {
            call(transferred);
            calledAt = time.nanoTime();
        }
    }

    /** Calls the listener now. */
    void call(long transferred) {
        try {
            listener.onProgress(transferred, total);
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (!failed) {
                failed = true;
                log.error("onProgress listener failed", failure);
            }
        }
    }
}
