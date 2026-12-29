package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
        new UnansweredRequests(1000, 4).answer(() -> {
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

    // SEC-ENGINE-012 AC-9
    @Test(timeout = 30000)
    public void SEC_ENGINE_012_AC9_blockedAnswersUseABoundedNumberOfThreads() throws Exception {
        UnansweredRequests requests = new UnansweredRequests(1000, 2);
        Set<Thread> threads = ConcurrentHashMap.newKeySet();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(20);
        for (int i = 0; i < 20; i++) {
            requests.answer(() -> {
                threads.add(Thread.currentThread());
                awaitQuietly(release);
                done.countDown();
            }, failure -> { });
        }
        release.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals(2, threads.size());
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
