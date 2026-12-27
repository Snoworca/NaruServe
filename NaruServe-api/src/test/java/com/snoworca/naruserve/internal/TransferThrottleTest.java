package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** The credit of a throttle, and what ends its waits. */
public class TransferThrottleTest {

    private static final long TIB = 1099511627776L;

    private final FakeTransferTime time = new FakeTransferTime();

    private static void pass(TransferThrottle throttle, long bytes) {
        throttle.await(bytes);
        throttle.spend(bytes);
    }

    @Test
    public void FR_HTTP_040_AC1_bytesPassAtTheRateForEveryRate() { // FR-HTTP-040 AC-1
        for (long rate : new long[] {1, 5, 9, 1000, 1048576, TIB}) {
            FakeTransferTime own = new FakeTransferTime();
            TransferThrottle throttle = new TransferThrottle(rate, own);
            assertEquals(Math.max(1, rate / 10), throttle.burst());
            long passed = 0;
            for (int i = 0; i < 60; i++) {
                pass(throttle, throttle.burst());
                passed += throttle.burst();
            }
            double ideal = (passed - throttle.burst()) * 1e9 / rate;
            assertEquals("rate " + rate, ideal, own.waited(), 100);
            for (long wait : own.waits()) {
                assertTrue(rate + ": " + wait, wait <= Math.max(100000000L, 1000000000L / rate + 1));
            }
        }
    }

    @Test
    public void FR_HTTP_040_AC1_aPauseEarnsNoMoreThanOneBurst() { // FR-HTTP-040 AC-1
        TransferThrottle throttle = new TransferThrottle(1000, time);
        pass(throttle, 100);
        time.advance(TimeUnit.HOURS.toNanos(1));
        pass(throttle, 100);
        assertEquals(0, time.waited());
        pass(throttle, 100);
        assertEquals(100000000L, time.waited());
    }

    @Test(timeout = 30000)
    public void FR_HTTP_040_AC7_aReleaseEndsARunningWaitAndTheLimit() throws Exception { // FR-HTTP-040 AC-7
        TransferThrottle throttle = new TransferThrottle(1, new TransferTime() {
            @Override
            public long nanoTime() {
                return 0;
            }

            @Override
            public void await(Object monitor, long nanos) throws InterruptedException {
                monitor.wait(); // only a notification ends it
            }
        });
        CountDownLatch done = new CountDownLatch(1);
        Thread waiting = new Thread(() -> {
            for (int i = 0; i < 1000; i++) {
                pass(throttle, 1);
            }
            done.countDown();
        }, "transfer-throttle");
        waiting.start();
        while (waiting.getState() != Thread.State.WAITING) {
            Thread.sleep(1);
        }
        throttle.release();
        assertTrue("1000 bytes at 1 per second", done.await(10, TimeUnit.SECONDS));
    }

    @Test
    public void FR_HTTP_040_AC7_anInterruptEndsTheLimitAndStaysSet() { // FR-HTTP-040 AC-7
        TransferThrottle throttle = new TransferThrottle(1, time);
        pass(throttle, 1);
        Thread.currentThread().interrupt();
        pass(throttle, 1);
        assertTrue(Thread.interrupted());
        assertEquals(0, time.waited());
        pass(throttle, 1);
        assertFalse(Thread.interrupted());
        assertEquals(0, time.waited());
    }
}
