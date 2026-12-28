package com.snoworca.naruserve.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * The throttles of one app that wait right now. The shutdown ends their waits, and none begins after it, so every
 * transfer goes on without its limit. A throttle is here only during a wait and so cannot be left behind.
 */
// @req REL-HTTP-001
final class ThrottleWaits {

    // Guarded by this; a throttle comes in holding its own monitor, so none is called while this one is held. It is
    // here once for each of its waits: threads that read one upload together wait side by side.
    private final List<TransferThrottle> waiting = new ArrayList<>();
    private boolean ended;

    /** Notes that {@code throttle} is about to wait; false when it must not, because the app shuts down. */
    synchronized boolean enter(TransferThrottle throttle) {
        if (ended) {
            return false;
        }
        waiting.add(throttle);
        return true;
    }

    synchronized void leave(TransferThrottle throttle) {
        waiting.remove(throttle);
    }

    /** Ends every running wait at once and allows no other. */
    void end() {
        List<TransferThrottle> running;
        synchronized (this) {
            ended = true;
            running = new ArrayList<>(waiting);
        }
        for (TransferThrottle throttle : running) {
            throttle.release();
        }
    }
}
