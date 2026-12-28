package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongUnaryOperator;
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

    private final TransferHarness http = new TransferHarness();

    // PERF-HTTP-001 AC-4: at every rate, for a body in one piece, a stream and an upload that is read and skipped
    @Test
    public void PERF_HTTP_001_AC4_noChunkIsLargerThanATenthOfTheRate() {
        for (long rate : new long[] {1, 5, 19, 1000, 50000, 81920, 1048576}) {
            int most = (int) Math.max(1, rate / 10);
            int size = (int) Math.min(200000, 7L * most + 3);
            for (boolean stream : new boolean[] {false, true}) {
                TransferHarness.Exchange ex = http.run(http.get(), (req, res) -> {
                    res.throttle(rate);
                    if (stream) {
                        res.stream(http.new Source(size), "text/plain");
                    } else {
                        res.send(new byte[size]);
                    }
                });
                assertEquals(size, ex.writes.sum());
                assertTrue(rate + " " + ex.writes.sizes, Collections.max(ex.writes.sizes) <= most);
            }
            for (boolean skip : new boolean[] {false, true}) {
                TransferHarness.Source source = http.new Source(size);
                http.run(http.post(source, "Content-Length", "" + size), (req, res) -> {
                    req.throttle(rate);
                    InputStream in = req.bodyStream();
                    long taken = 0;
                    while (taken < size) {
                        long n = skip ? in.skip(size) : in.read(new byte[size]);
                        assertTrue(rate + ": " + n, n > 0 && n <= most);
                        taken += n;
                    }
                    assertEquals(size, taken);
                    res.send("ok");
                });
                assertTrue(rate + " " + source.asked.sizes, Collections.max(source.asked.sizes) <= most);
            }
        }
    }

    // PERF-HTTP-001 AC-1, PERF-HTTP-001 AC-2, PERF-HTTP-001 AC-3: timers of a background process, as measured on macOS:
    // a short wait takes eight times as long and a long one 150 ms more, which is above the 100 ms that credit keeps
    @Test
    public void PERF_HTTP_001_AC1_AC2_AC3_lateTimersDoNotSlowTheTransfer() {
        long ms = TimeUnit.MILLISECONDS.toNanos(1);
        for (LongUnaryOperator timer : Arrays.<LongUnaryOperator>asList(n -> n, n -> n + ms,
                n -> Math.max(ms, Math.min(8 * n, n + 150 * ms)))) {
            http.time.takes = timer;
            for (long rate : new long[] {5, 1000, 1048576}) {
                int size = (int) (5 * rate + rate / 10);
                assertRate(rate, http.run(http.get(), (req, res) -> res.throttle(rate).send(new byte[size])).writes);
                for (int buffer : new int[] {8192, 1 << 20}) {
                    TransferHarness.Source upload = http.new Source(size);
                    TransferHarness.Passes taken = new TransferHarness.Passes();
                    http.run(http.post(upload, "Content-Length", "" + size), (req, res) -> {
                        req.throttle(rate);
                        InputStream in = req.bodyStream(size);
                        for (int n; (n = in.read(new byte[buffer])) >= 0; ) {
                            taken.add(http.time.nanoTime(), n);
                        }
                        res.send("ok");
                    });
                    assertRate(rate, taken);
                }
            }
        }
    }

    /** The bytes behind the first pass over the time they took. */
    private static void assertRate(long rate, TransferHarness.Passes passes) {
        double seconds = (passes.at.get(passes.at.size() - 1) - passes.at.get(0)) / 1e9;
        double measured = (passes.sum() - passes.sizes.get(0)) / seconds;
        assertTrue(measured + " of " + rate, measured >= 0.9 * rate && measured <= 1.1 * rate);
    }

    // PERF-HTTP-001 AC-5: the source of a response, its peer, and the peer of an upload stand still for 2 seconds
    @Test
    public void PERF_HTTP_001_AC5_aPauseEarnsNoMoreThanATenthOfASecond() {
        for (long rate : new long[] {1, 9, 19, 1000, 50000, 1048576}) {
            int size = (int) (12 * Math.max(1, rate / 10));
            Runnable pause = pauseAtThird();
            TransferHarness.Source slow = http.new Source(size);
            slow.beforeRead = pause;
            assertBounded(rate, size, http.run(http.get(), (req, res) ->
                    res.throttle(rate).stream(slow, "text/plain")).writes);

            TransferHarness.Exchange slowPeer = http.get();
            slowPeer.beforeWrite = pauseAtThird();
            assertBounded(rate, size, http.run(slowPeer, (req, res) -> res.throttle(rate).send(new byte[size])).writes);

            TransferHarness.Source upload = http.new Source(size);
            upload.beforeRead = pauseAtThird();
            TransferHarness.Passes taken = new TransferHarness.Passes();
            http.run(http.post(upload, "Content-Length", "" + size), (req, res) -> {
                req.throttle(rate);
                InputStream in = req.bodyStream(size);
                for (int n; (n = in.read(new byte[size])) >= 0; ) {
                    taken.add(http.time.nanoTime(), n);
                }
                res.send("ok");
            });
            assertBounded(rate, size, taken);
        }
    }

    private Runnable pauseAtThird() {
        AtomicInteger count = new AtomicInteger();
        return () -> {
            if (count.incrementAndGet() == 3) {
                http.time.advance(TimeUnit.SECONDS.toNanos(2));
            }
        };
    }

    /** Every period of t seconds holds at most rate * (t + 0.1) bytes, or rate * t + 1 below 10 per second. */
    private static void assertBounded(long rate, long size, TransferHarness.Passes passes) {
        assertEquals(size, passes.sum());
        double burst = rate < 10 ? 1 : rate / 10.0;
        for (int from = 0; from < passes.at.size(); from++) {
            long bytes = 0;
            for (int to = from; to < passes.at.size(); to++) {
                bytes += passes.sizes.get(to);
                double seconds = (passes.at.get(to) - passes.at.get(from)) / 1e9;
                assertTrue(rate + ": " + bytes + " bytes in " + seconds + " s", bytes <= rate * seconds + burst + 1e-3);
            }
        }
    }

    @Test
    public void PERF_HTTP_001_AC6_oneBytePerSecondPassesByteByByte() { // PERF-HTTP-001 AC-6
        TransferHarness.Exchange ex = http.run(http.get(), (req, res) -> res.throttle(1).send("abc"));
        assertEquals("abc", ex.recording.body.toString());
        assertEquals(Arrays.asList(1, 1, 1), ex.writes.sizes);
        assertEquals(2000000000L, http.time.waited());
        http.run(http.post(http.new Source(3), "Content-Length", "3"), (req, res) -> {
            req.throttle(1);
            InputStream in = req.bodyStream();
            for (int i = 0; i < 3; i++) {
                assertEquals(1, in.read(new byte[100]));
            }
            assertEquals(-1, in.read(new byte[100]));
            res.send("ok");
        });
        assertEquals(4000000000L, http.time.waited());
    }
}
