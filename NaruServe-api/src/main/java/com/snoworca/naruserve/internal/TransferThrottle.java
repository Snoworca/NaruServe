package com.snoworca.naruserve.internal;

/**
 * Keeps one transfer at a rate. Time earns credit in bytes, at most 100 ms worth and never less than one byte, and
 * bytes pass only against credit, so a pause earns no larger burst and a late wake-up is made good. One thread
 * transfers; any thread may {@link #release}.
 */
// @req FR-HTTP-040
final class TransferThrottle {

    private static final double NANOS_PER_SECOND = 1e9;

    private final long rate;
    private final long burst;
    private final TransferTime time;
    // Guarded by this.
    private double credit;
    private long earnedUntil;
    private boolean released;

    TransferThrottle(long bytesPerSecond, TransferTime time) {
        this.rate = bytesPerSecond;
        this.burst = Math.max(1, bytesPerSecond / 10);
        this.time = time;
        this.credit = burst;
        this.earnedUntil = time.nanoTime();
    }

    /** The most bytes that may pass at once. */
    long burst() {
        return burst;
    }

    /**
     * Returns once {@code bytes}, at most {@link #burst}, may pass; {@link #spend} then takes what did pass. The
     * caller holds no lock. An interrupt ends the limit and stays set: the thread goes on as without a throttle.
     */
    synchronized void await(long bytes) {
        while (!released) {
            earn();
            double missing = bytes - credit;
            if (missing <= 0) {
                return;
            }
            try {
                time.await(this, (long) Math.ceil(missing * NANOS_PER_SECOND / rate));
            } catch (InterruptedException e) {
                released = true;
                Thread.currentThread().interrupt();
            }
        }
    }

    synchronized void spend(long bytes) {
        credit -= bytes;
    }

    /** Ends a running wait at once and the limit for the rest of the transfer. */
    synchronized void release() {
        released = true;
        notifyAll();
    }

    private void earn() {
        long now = time.nanoTime();
        credit = Math.min(burst, credit + (now - earnedUntil) * (double) rate / NANOS_PER_SECOND);
        earnedUntil = now;
    }
}
