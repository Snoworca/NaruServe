package com.snoworca.naruserve.internal;

import org.jspecify.annotations.Nullable;

/**
 * Paces and counts one body transfer with settings, on the thread that transfers. For every chunk it goes:
 * {@link #chunk} and {@link #await}, or {@link #awaitSome}, the transfer itself, {@link #passed}; then {@link #finish} at the normal end.
 */
// @req FR-HTTP-040
// @req FR-HTTP-041
// @req REL-HTTP-001
final class TransferMeter {

    private final long total;
    private final @Nullable TransferThrottle throttle;
    private final @Nullable TransferProgress progress;
    private long transferred;
    private boolean finished;
    private volatile boolean aborted;
    private volatile boolean silent;

    /** {@code total} is the body length, or -1 when unknown. */
    TransferMeter(long total, @Nullable TransferThrottle throttle, @Nullable TransferProgress progress) {
        this.total = total;
        this.throttle = throttle;
        this.progress = progress;
    }

    /** The most of {@code wanted} bytes, above 0, that the next chunk may have; it waits for no byte past the end. */
    long chunk(long wanted) {
        if (throttle == null || finished) {
            return wanted;
        }
        return Math.min(left(wanted), throttle.chunk());
    }

    private long left(long wanted) {
        return total < 0 ? wanted : Math.max(1, Math.min(wanted, total - transferred));
    }

    /**
     * Returns once {@code bytes}, at most a {@link #chunk}, may pass: true, or false when they may not, because the
     * throttled transfer was aborted.
     */
    boolean await(long bytes) {
        if (throttle == null || finished) {
            return true;
        }
        throttle.await(bytes);
        return !aborted;
    }

    /** Returns how many of {@code wanted} bytes, above 0, may pass now, after the wait for them; 0 once aborted. */
    long awaitSome(long wanted) {
        if (throttle == null || finished) {
            return wanted;
        }
        long granted = throttle.awaitSome(left(wanted));
        return aborted ? 0 : granted;
    }

    /** {@code bytes} went through; the last ones of a known length are left to the call of {@link #finish}. */
    void passed(long bytes) {
        transferred += bytes;
        if (throttle != null) {
            throttle.spend(bytes);
        }
        if (progress != null && !silent && !complete()) {
            progress.advanced(transferred);
        }
    }

    /** Whether all bytes of a known length went through. */
    boolean complete() {
        return transferred == total;
    }

    /** The source reported its end, which is a normal one unless it misses bytes of a known length. */
    void sourceEnded() {
        if (total < 0 || complete()) {
            finish();
        }
    }

    /** The transfer ended normally: the last call of the listener, once. */
    void finish() {
        if (!finished) {
            finished = true;
            if (progress != null && !silent) {
                progress.call(transferred);
            }
        }
    }

    /** A read failed: no call of the listener starts from here on, also when the transfer goes on. */
    void broke() {
        silent = true;
    }

    /**
     * The transfer broke off before its end, seen on any thread: a running wait ends at once and no call of the
     * listener starts from here on.
     */
    void abort() {
        broke();
        aborted = true;
        if (throttle != null) {
            throttle.release();
        }
    }
}
