package com.snoworca.naruserve.internal;

/**
 * Keeps one transfer at a rate. Time earns credit in bytes, at most 100 ms worth and never less than one byte, and
 * bytes pass only against credit, so a pause earns no larger burst and a late wake-up is made good. One thread
 * transfers, and threads that read one upload together share its credit; any thread may {@link #release}.
 */
// @req FR-HTTP-040
// @req PERF-HTTP-001
// @req REL-HTTP-001
final class TransferThrottle {

    private static final double NANOS_PER_SECOND = 1e9;
    /** The largest {@link #lateness}, which every transfer starts from. */
    private static final double MAX_LATENESS = 16;

    private final long rate;
    private final long burst;
    private final TransferTime time;
    private final ThrottleWaits waits;
    // Guarded by this.
    private double credit;
    private long earnedUntil;
    private boolean released;
    /**
     * How many times longer than asked for waits may last, half as much again as the last one did. The system may
     * group the timers of a background process, and a wait that ends more than 100 ms late would lose credit; so a
     * wait is this much shorter and is repeated.
     */
    private double lateness = MAX_LATENESS;

    /** A throttle that no shutdown ends. */
    TransferThrottle(long bytesPerSecond, TransferTime time) {
        this(bytesPerSecond, time, new ThrottleWaits());
    }

    /** A throttle whose waits {@code waits} may end. */
    TransferThrottle(long bytesPerSecond, TransferTime time, ThrottleWaits waits) {
        this.rate = bytesPerSecond;
        this.burst = Math.max(1, bytesPerSecond / 10);
        this.time = time;
        this.waits = waits;
        this.credit = burst;
        this.earnedUntil = time.nanoTime();
    }

    /**
     * The most bytes to wait for at once, half a burst but at least one byte; no bound once the limit ended. A wait
     * for a whole burst would end with credit at its cap, where the time that the wait took too long earns nothing.
     */
    synchronized long chunk() {
        return released ? Long.MAX_VALUE : Math.max(1, burst / 2);
    }

    /**
     * Returns once {@code bytes}, at most a {@link #chunk}, may pass; {@link #spend} then takes what did pass. The
     * caller holds no lock. An interrupt ends the limit and stays set: the thread goes on as without a throttle.
     */
    synchronized void await(long bytes) {
        while (!released) {
            earn();
            double missing = (bytes - credit) * NANOS_PER_SECOND / rate;
            if (missing < 0.5) { // less than the clock can tell
                return;
            }
            if (!waits.enter(this)) {
                released = true;
                return;
            }
            try {
                long asked = Math.max(1, Math.round(missing / lateness));
                time.await(this, asked);
                double late = (time.nanoTime() - earnedUntil) / (double) asked;
                lateness = Math.max(1, Math.min(MAX_LATENESS, Math.max(1.5 * late, lateness / 2)));
            } catch (InterruptedException e) {
                released = true;
                Thread.currentThread().interrupt();
            } finally {
                waits.leave(this);
            }
        }
    }

    /** Returns once some of {@code wanted} bytes, a {@link #chunk} unless fewer are wanted, may pass, and how many. */
    synchronized long awaitSome(long wanted) {
        long least = Math.min(wanted, chunk());
        await(least);
        return released ? wanted : Math.max(least, Math.min(wanted, (long) credit));
    }

    /** {@code bytes} passed. The time that they took earns first, so that a pause in it counts for one burst only. */
    synchronized void spend(long bytes) {
        earn();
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
