package com.snoworca.naruserve.internal;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Calls back when a request has had no answer for {@code responseTimeout} after its last callback returned. The
 * engine cannot tell that the client of such a request is gone, and the request holds a worker while it waits. The one
 * daemon thread starts with the first waiting request and ends when none waits.
 */
// @req SEC-ENGINE-012
final class UnansweredRequests {

    /** The default {@code responseTimeout}: 5 minutes. */
    static final long DEFAULT_TIMEOUT_MILLIS = 300000;

    private static final long IDLE_THREAD_SECONDS = 1;

    private final ScheduledThreadPoolExecutor exec;
    private final long timeoutMillis;

    UnansweredRequests(long timeoutMillis) {
        this.timeoutMillis = timeoutMillis;
        exec = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "naruserve-response-timeout");
            t.setDaemon(true);
            return t;
        });
        exec.setRemoveOnCancelPolicy(true);
        exec.setKeepAliveTime(IDLE_THREAD_SECONDS, TimeUnit.SECONDS);
        exec.allowCoreThreadTimeOut(true);
    }

    long timeoutMillis() {
        return timeoutMillis;
    }

    /** Runs {@code expired} once after the timeout unless the result is cancelled first. */
    ScheduledFuture<?> watch(Runnable expired) {
        return exec.schedule(expired, timeoutMillis, TimeUnit.MILLISECONDS);
    }
}
