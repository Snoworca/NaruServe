package com.snoworca.naruserve.internal;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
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

    /** Takes what a failed answer threw. */
    interface FailedAnswer {
        void report(Throwable failure);
    }

    private static final long IDLE_THREAD_SECONDS = 1;

    private final ScheduledThreadPoolExecutor exec;
    private final ThreadPoolExecutor answers;
    private final long timeoutMillis;

    UnansweredRequests(long timeoutMillis) {
        this.timeoutMillis = timeoutMillis;
        exec = new ScheduledThreadPoolExecutor(1, r -> daemon(r, "naruserve-response-timeout"));
        exec.setRemoveOnCancelPolicy(true);
        exec.setKeepAliveTime(IDLE_THREAD_SECONDS, TimeUnit.SECONDS);
        exec.allowCoreThreadTimeOut(true);
        answers = new ThreadPoolExecutor(0, Integer.MAX_VALUE, IDLE_THREAD_SECONDS, TimeUnit.SECONDS,
                new SynchronousQueue<>(), r -> daemon(r, "naruserve-response-timeout-answer"));
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    long timeoutMillis() {
        return timeoutMillis;
    }

    /**
     * Runs what answers an expired request apart from the clock. Every such request still holds a worker of the engine,
     * which bounds the threads; without a free one the clock runs it. A failure goes to {@code failed}, because an
     * uncaught exception ends the process on Android.
     */
    // @req SEC-ENGINE-012 AC-7 AC-8
    void answer(Runnable action, FailedAnswer failed) {
        Runnable guarded = () -> {
            try {
                action.run();
            } catch (Throwable failure) {
                failed.report(failure);
            }
        };
        try {
            answers.execute(guarded);
        } catch (RejectedExecutionException | OutOfMemoryError noThread) {
            guarded.run();
        }
    }

    /** Runs {@code expired} once after the timeout unless the result is cancelled first. */
    ScheduledFuture<?> watch(Runnable expired) {
        return exec.schedule(expired, timeoutMillis, TimeUnit.MILLISECONDS);
    }
}
