package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

/** An uncaught exception ends the process of an Android app, so none may leave the thread that answers for the app. */
// @req SEC-ENGINE-012
public class UnansweredRequestsTest {

    // SEC-ENGINE-012 AC-8
    @Test(timeout = 30000)
    public void SEC_ENGINE_012_AC8_aFailedAnswerIsReportedAndDoesNotLeaveItsThread() throws Exception {
        AtomicReference<Throwable> uncaught = new AtomicReference<>();
        AtomicReference<Throwable> reported = new AtomicReference<>();
        AtomicReference<Thread> thread = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        IllegalStateException lost = new IllegalStateException("response is COMMITTED");
        new UnansweredRequests(1000).answer(() -> {
            Thread.currentThread().setUncaughtExceptionHandler((t, e) -> uncaught.set(e));
            thread.set(Thread.currentThread());
            throw lost;
        }, failure -> {
            reported.set(failure);
            done.countDown();
        });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        thread.get().join(TimeUnit.SECONDS.toMillis(10));
        assertEquals(lost, reported.get());
        assertNull(uncaught.get());
    }
}
