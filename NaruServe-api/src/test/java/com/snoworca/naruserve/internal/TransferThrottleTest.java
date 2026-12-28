package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.BodyAlreadyConsumedException;
import com.snoworca.naruserve.testing.ClosingSource;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
            assertEquals("half of 100 ms", Math.max(1, rate / 10 / 2), throttle.chunk());
            long passed = 0;
            for (int i = 0; i < 60; i++) {
                pass(throttle, throttle.chunk());
                passed += throttle.chunk();
            }
            double ideal = (passed - Math.max(1, rate / 10)) * 1e9 / rate;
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

    // PERF-HTTP-001, no criterion of its own: TransferMeter.awaitSome waits for no byte that the declared length lacks
    @Test
    public void aThrottledUploadWaitsForNoBytePastItsDeclaredEnd() {
        for (boolean skip : new boolean[] {false, true}) {
            long before = http.time.waited();
            http.run(upload(120), (req, res) -> {
                InputStream in = req.throttle(1000).bodyStream(); // a burst of 100 bytes, chunks of 50
                assertEquals(100, skip ? in.skip(8192) : in.read(new byte[8192]));
                assertEquals(20, skip ? in.skip(8192) : in.read(new byte[8192]));
                res.send("ok");
            });
            assertEquals("20 bytes at 1000 per second", 20000000, http.time.waited() - before, 100);
        }
    }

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

    // PERF-HTTP-001 AC-1, PERF-HTTP-001 AC-2, PERF-HTTP-001 AC-3: how long timed waits really took, on average, in a
    // process that macOS runs in the background; from 1 to 25 ms measured, 85 ms more above that
    @Test
    public void PERF_HTTP_001_AC1_AC2_AC3_backgroundTimersDoNotSlowTheTransfer() {
        double[] asked = {1, 3, 12, 25, 1000};
        double[] took = {26, 83, 96, 103, 1085};
        http.time.takes = nanos -> {
            double ms = Math.max(1, nanos / 1e6);
            int i = 1;
            while (asked[i] < ms) {
                i++;
            }
            double part = (ms - asked[i - 1]) / (asked[i] - asked[i - 1]);
            return (long) ((took[i - 1] + part * (took[i] - took[i - 1])) * 1e6);
        };
        for (long rate : new long[] {100, 1000, 50000, 81920, 100000, 1048576}) {
            int size = (int) (5 * rate + rate / 10);
            assertRate(rate, http.run(http.get(), (req, res) -> res.throttle(rate).send(new byte[size])).writes);
            TransferHarness.Passes taken = new TransferHarness.Passes();
            http.run(http.post(http.new Source(size), "Content-Length", "" + size), (req, res) -> {
                req.throttle(rate);
                InputStream in = req.bodyStream(size);
                for (int n; (n = in.read(new byte[1 << 20])) >= 0; ) {
                    taken.add(http.time.nanoTime(), n);
                }
                res.send("ok");
            });
            assertRate(rate, taken);
        }
    }

    // PERF-HTTP-001 AC-3: where a tenth of the rate is one byte, the time after the wait for it earns nothing, so a
    // wait has to stay short of its end: when all timers are late, and when one of them now and then is not
    @Test
    public void PERF_HTTP_001_AC3_lateTimersDoNotSlowATransferOfSingleBytes() { // PERF-HTTP-001 AC-3
        long ms = TimeUnit.MILLISECONDS.toNanos(1);
        AtomicInteger waits = new AtomicInteger();
        for (LongUnaryOperator timer : Arrays.<LongUnaryOperator>asList(n -> Math.min(8 * n, n + 30 * ms),
                n -> (waits.getAndIncrement() % 6 == 0 ? n : 8 * n) + ms)) {
            http.time.takes = timer;
            for (long rate : new long[] {15, 17, 19}) {
                waits.set(0);
                byte[] body = new byte[(int) (5 * rate + 1)];
                assertRate(rate, http.run(http.get(), (req, res) -> res.throttle(rate).send(body)).writes);
            }
        }
    }

    // PERF-HTTP-001 AC-2: an engine that gives 4096 bytes at most, as the TinyHttpd adapter does, or that has less
    @Test
    public void PERF_HTTP_001_AC2_shortReadsDoNotSlowTheUpload() {
        long ms = TimeUnit.MILLISECONDS.toNanos(1);
        for (LongUnaryOperator timer : Arrays.<LongUnaryOperator>asList(n -> n, n -> n + ms, n -> n + 5 * ms)) {
            http.time.takes = timer;
            for (long rate : new long[] {1000, 100000, 1048576, 10485760}) {
                for (int most : new int[] {1, 7, 1460, 4096}) {
                    if (rate / most > 3000) {
                        continue; // the test keeps a record of each read
                    }
                    int size = (int) (5 * rate + rate / 10);
                    for (int buffer : new int[] {8192, 1 << 17, 1 << 20}) {
                        TransferHarness.Source upload = http.new Source(size);
                        upload.most = most;
                        TransferHarness.Passes taken = new TransferHarness.Passes();
                        http.run(http.post(upload, "Content-Length", "" + size), (req, res) -> {
                            req.throttle(rate);
                            InputStream in = req.bodyStream(size);
                            byte[] b = new byte[buffer];
                            for (int n; (n = in.read(b)) >= 0; ) {
                                taken.add(http.time.nanoTime(), n);
                            }
                            res.send("ok");
                        });
                        assertEquals(size, taken.sum());
                        assertRate(rate, taken);
                    }
                }
            }
        }
    }

    // PERF-HTTP-001 AC-1, REL-HTTP-001 AC-7: System.nanoTime has no fixed origin, it may be below 0
    @Test
    public void PERF_HTTP_001_AC1_REL_HTTP_001_AC7_aNegativeClockMakesNoDifference() {
        time.advance(-TimeUnit.HOURS.toNanos(1));
        TransferThrottle throttle = new TransferThrottle(1000, time);
        for (int i = 0; i < 10; i++) {
            pass(throttle, throttle.chunk());
        }
        assertEquals(400000000L, time.waited(), 100);
        assertTrue(time.waits().toString(), Collections.max(time.waits()) <= 100000000L);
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

    private interface Call {
        void run() throws Exception;
    }

    /** Runs {@code call} on another thread and fails unless it returns while the transfer still waits. */
    private void returnsDuringTheWait(String name, Call call) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            call.run();
            return null;
        });
        Thread thread = new Thread(task, "during-the-wait");
        thread.setDaemon(true);
        thread.start();
        try {
            task.get(5, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new AssertionError(name + " waits", e);
        }
    }

    private static TransferHarness.Body down(int size) {
        return (req, res) -> res.throttle(1).send(new byte[size]);
    }

    /** Reads all of a throttled upload; a failure goes to {@link #failure}. */
    private TransferHarness.Body up() {
        return (req, res) -> {
            InputStream in = req.throttle(1).bodyStream();
            taken = 0;
            failure = null;
            try {
                for (int n; (n = in.read(new byte[100])) >= 0; ) {
                    taken += n;
                }
                res.send("ok");
            } catch (IOException e) {
                failure = e;
            }
        };
    }

    private volatile long taken;
    private volatile IOException failure;

    private TransferHarness.Exchange upload(int size) {
        return http.post(http.new Source(size), "Content-Length", "" + size);
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC1_nobodyWaitsForTheWait() throws Exception { // REL-HTTP-001 AC-1
        http.time.hold = true;
        for (boolean late : new boolean[] {false, true}) {
            for (boolean upload : new boolean[] {false, true}) {
                AtomicInteger aborts = new AtomicInteger();
                TransferHarness.Exchange ex = upload ? upload(1000) : http.get();
                Thread transfer = http.start(ex, late, upload ? up() : down(1000));
                http.time.awaitHeld();
                returnsDuringTheWait("isCommitted", () -> assertEquals(!upload, http.response.isCommitted()));
                returnsDuringTheWait("onAbort", () -> http.response.onAbort(aborts::incrementAndGet));
                returnsDuringTheWait("bodyStream", () -> {
                    try {
                        http.request.bodyStream();
                    } catch (IllegalStateException | BodyAlreadyConsumedException e) {
                        // an answer all the same
                    }
                });
                returnsDuringTheWait("the exchange", () -> {
                    synchronized (ex) {
                        assertEquals(0, aborts.get());
                    }
                });
                returnsDuringTheWait("abort", () -> http.response.abort(null));
                assertEquals(1, aborts.get());
                http.join(transfer);
            }
        }
    }

    // REL-HTTP-001 AC-5, REL-HTTP-001 AC-6: by the app, by the adapter, and by an adapter once the answer was sent
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC5_AC6_anAbortEndsTheWait() throws Exception {
        http.time.hold = true;
        for (boolean late : new boolean[] {false, true}) {
            for (boolean byAdapter : new boolean[] {false, true}) {
                AtomicInteger aborts = new AtomicInteger();
                ClosingSource source = new ClosingSource(1000);
                TransferHarness.Exchange ex = http.get();
                Thread transfer = http.start(ex, late, (req, res) -> {
                    res.onAbort(aborts::incrementAndGet);
                    res.throttle(1).file(source, "text/plain");
                });
                http.time.awaitHeld();
                abort(ex, byAdapter);
                assertEquals("before abort returns", 1, aborts.get());
                http.join(transfer);
                assertEquals(1, ex.recording.body.size());
                assertEquals(0, ex.recording.finishes.get());
                assertEquals(Arrays.asList("open(0)", "read", "stream.close", "source.close"), source.events());

                TransferHarness.Exchange sent = upload(1000);
                transfer = http.start(sent, late, up());
                http.time.awaitHeld();
                abort(sent, byAdapter);
                http.join(transfer);
                assertEquals(1, taken);
                assertTrue("a read after the abort", failure != null);
            }
        }
        TransferHarness.Exchange unreported = upload(1000);
        unreported.reportsNoAbort = true;
        Thread silent = http.start(unreported, false, up());
        http.time.awaitHeld();
        http.response.abort(null);
        http.join(silent);
        assertEquals(1, taken);
        assertTrue("on an adapter that reports no abort", failure != null);
        // the request lives until its handler returns, also when the answer is complete
        TransferHarness.Exchange answered = upload(1000);
        Thread transfer = http.start(answered, false, (req, res) -> {
            res.send("early");
            up().on(req, res);
        });
        http.time.awaitHeld();
        answered.abort();
        http.join(transfer);
        assertEquals(1, taken);
        assertTrue(failure != null);
        assertNothingWaits();
    }

    /** The wait of the transfer does not depend on what the adapter does with the abort. */
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC5_AC6_theWaitEndsAlsoWhenTheAdapterFailsToAbort() throws Exception {
        http.time.hold = true;
        for (boolean download : new boolean[] {true, false}) {
            TransferHarness.Exchange ex = download ? http.get() : upload(1000);
            IllegalStateException failed = new IllegalStateException("the adapter failed");
            ex.beforeAbort = () -> {
                throw failed;
            };
            Thread transfer = http.start(ex, false, download ? down(1000) : up());
            http.time.awaitHeld();
            try {
                http.response.abort(null);
                fail("the failure of the adapter is lost");
            } catch (IllegalStateException e) {
                assertSame(failed, e);
            }
            http.join(transfer);
            if (download) {
                assertEquals(1, ex.recording.body.size());
            } else {
                assertEquals(1, taken);
                assertTrue("a read after the abort", failure != null);
            }
        }
        assertNothingWaits();
    }

    /** An abort listener that takes its time does not prolong the wait: that is over before the first one runs. */
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC5_AC6_theWaitEndsBeforeTheAbortListenersRun() throws Exception {
        http.time.hold = true;
        for (boolean download : new boolean[] {true, false}) {
            AtomicInteger waitingStill = new AtomicInteger(-1);
            TransferHarness.Exchange ex = download ? http.get() : upload(1000);
            ex.reportsNoAbort = true; // or that hook would end the wait of an upload
            Thread transfer = http.start(ex, false, (req, res) -> {
                res.onAbort(() -> {
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                    while (!waiting().isEmpty() && System.nanoTime() < deadline) {
                        Thread.yield();
                    }
                    waitingStill.set(waiting().size());
                });
                (download ? down(1000) : up()).on(req, res);
            });
            http.time.awaitHeld();
            http.response.abort(null);
            http.join(transfer);
            assertEquals(download ? "download" : "upload", 0, waitingStill.get());
        }
    }

    /** The read that an abort wakes must see it, so the abort is on record before the wait can end. */
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC6_theAbortIsOnRecordBeforeTheWaitEnds() throws Exception { // REL-HTTP-001 AC-6
        TransferThrottle throttle = new TransferThrottle(1, time);
        TransferMeter meter = new TransferMeter(-1, throttle, null);
        Thread abort = new Thread(meter::abort, "abort");
        abort.setDaemon(true);
        synchronized (throttle) { // as a waiting read that wakes up has it
            abort.start();
            while (abort.getState() != Thread.State.BLOCKED) {
                Thread.yield();
            }
            Field aborted = TransferMeter.class.getDeclaredField("aborted");
            aborted.setAccessible(true);
            assertTrue(aborted.getBoolean(meter));
        }
        abort.join();
        assertEquals(0, meter.awaitSome(100));
    }

    /**
     * An abort on another thread at any moment of the {@code bodyStream} call is not lost. The rounds end after two
     * seconds, on a slow machine once there were enough of them to meet the moment.
     */
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC6_anAbortWhileTheBodyStreamIsMadeIsNotLost() throws Exception { // REL-HTTP-001 AC-6
        int leastRounds = 30000;
        int mostRounds = 60000;
        AtomicReference<DefaultRequest> next = new AtomicReference<>();
        AtomicInteger aborted = new AtomicInteger();
        AtomicBoolean done = new AtomicBoolean();
        Thread aborter = new Thread(() -> {
            for (int i = 0; i < mostRounds; i++) {
                DefaultRequest request;
                while ((request = next.getAndSet(null)) == null) {
                    if (done.get()) {
                        return;
                    }
                    Thread.yield();
                }
                for (long until = System.nanoTime() + i % 40 * 50; System.nanoTime() < until; ) {
                    // spreads the abort over the call
                }
                request.abortTransfer();
                aborted.incrementAndGet();
            }
        }, "aborter");
        aborter.setDaemon(true);
        aborter.start();
        AtomicInteger delivered = new AtomicInteger();
        long start = System.nanoTime();
        try {
            for (int i = 1; i <= mostRounds
                    && (i <= leastRounds || System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2)); i++) {
                int round = i;
                http.run(upload(100), (req, res) -> {
                    req.throttle(1);
                    next.set((DefaultRequest) req);
                    InputStream in = req.bodyStream();
                    while (aborted.get() < round) {
                        Thread.yield();
                    }
                    try {
                        in.read(new byte[100]);
                        delivered.incrementAndGet();
                    } catch (IOException expected) {
                        // the request was aborted
                    }
                });
            }
        } finally {
            done.set(true);
        }
        aborter.join();
        assertEquals("reads that deliver after the abort", 0, delivered.get());
    }

    private void abort(TransferHarness.Exchange ex, boolean byAdapter) {
        if (byAdapter) {
            ex.abort();
        } else {
            http.response.abort(null);
        }
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC6_noThrottledReadFollowsAnAbort() { // REL-HTTP-001 AC-6
        http.time.hold = true;
        TransferHarness.Source source = http.new Source(1000);
        http.run(http.post(source, "Content-Length", "1000"), (req, res) -> {
            res.abort(null);
            InputStream in = req.throttle(1).bodyStream();
            for (Callable<?> take : Arrays.<Callable<?>>asList(in::read, () -> in.read(new byte[5]), () -> in.skip(5))) {
                try {
                    take.call();
                } catch (IOException e) {
                    continue;
                }
                throw new AssertionError("delivered");
            }
        });
        assertEquals(Collections.emptyList(), source.asked.sizes);
        // the end that was reached before the abort stays an end
        http.time.hold = false;
        http.run(upload(2), (req, res) -> {
            InputStream in = req.throttle(1).bodyStream();
            assertEquals(1, in.read(new byte[5]));
            assertEquals(1, in.read(new byte[5]));
            res.abort(null);
            assertEquals(-1, in.read());
        });
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC6_aCloseEndsTheWaitToo() throws Exception { // REL-HTTP-001 AC-6
        http.time.hold = true;
        AtomicReference<InputStream> stream = new AtomicReference<>();
        Thread transfer = http.start(upload(1000), false, (req, res) -> {
            stream.set(req.throttle(1).bodyStream());
            assertEquals(1, stream.get().read(new byte[5]));
            try {
                stream.get().read();
            } catch (IOException e) {
                res.send("closed");
            }
        });
        http.time.awaitHeld();
        stream.get().close();
        http.join(transfer);
        assertEquals(200, ((DefaultResponse) http.response).statusCode());
        assertNothingWaits();
    }

    @Test
    public void REL_HTTP_001_AC7_noWaitIsLongerThan100MsOrOneByte() { // REL-HTTP-001 AC-7
        for (long rate : new long[] {1, 5, 1000, 1048576}) {
            int size = (int) Math.max(4, rate / 2);
            int before = http.time.waits().size();
            long most = Math.max(TimeUnit.MILLISECONDS.toNanos(100), TimeUnit.SECONDS.toNanos(1) / rate);
            for (LongUnaryOperator timer : Arrays.<LongUnaryOperator>asList(n -> n, n -> n + 100000000L, n -> n / 3 + 1)) {
                http.time.takes = timer;
                http.run(http.get(), (req, res) -> res.throttle(rate).send(new byte[size]));
                http.run(upload(size), (req, res) -> {
                    InputStream in = req.throttle(rate).bodyStream();
                    while (in.read(new byte[size]) >= 0) {
                        // to the end
                    }
                    res.send("ok");
                });
            }
            List<Long> all = http.time.waits();
            assertTrue(rate + "", Collections.max(all.subList(before, all.size())) <= most);
        }
    }

    @Test
    public void REL_HTTP_001_AC8_aThrottleAddsNoFlush() { // REL-HTTP-001 AC-8
        for (TransferHarness.Body send : Arrays.<TransferHarness.Body>asList((req, res) -> res.send(new byte[30000]),
                (req, res) -> res.stream(http.new Source(30000), "text/plain"),
                (req, res) -> res.file(new ClosingSource(30000), "text/plain"))) {
            int plain = http.run(http.get(), send).recording.flushes.get();
            assertEquals(plain, http.run(http.get(), (req, res) -> {
                res.throttle(20000);
                send.on(req, res);
            }).recording.flushes.get());
        }
    }

    // REL-HTTP-001 AC-9: in the handler, and on another thread after it returned
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC9_aShutdownEndsEveryWaitAndTheLimit() throws Exception {
        for (boolean late : new boolean[] {false, true}) {
            TransferHarness app = new TransferHarness();
            app.time.hold = true;
            app.app.listen(0);
            TransferHarness.Exchange ex = app.get();
            Thread transfer = app.start(ex, late, down(1000));
            app.time.awaitHeld();
            app.app.shutdown(10, TimeUnit.SECONDS);
            app.join(transfer);
            assertEquals(1000, ex.recording.body.size());
            assertEquals(1, ex.recording.finishes.get());
            assertEquals("one wait, and none after it", 1, app.time.waits().size());
            assertTrue("a released transfer goes on in whole chunks " + ex.writes.sizes, ex.writes.sizes.size() < 5);
        }
    }

    /** The shutdown ends the limit whether it comes in a wait or between two, for what is read and what is written. */
    @Test
    public void REL_HTTP_001_AC9_theShutdownLiftsTheChunkLimitToo() { // REL-HTTP-001 AC-9
        for (boolean inWait : new boolean[] {true, false}) {
            for (boolean read : new boolean[] {true, false}) {
                FakeTransferTime clock = new FakeTransferTime();
                ThrottleWaits waits = new ThrottleWaits();
                TransferThrottle throttle = new TransferThrottle(1, clock, waits);
                pass(throttle, 1);
                if (inWait) {
                    clock.onWait = waits::end;
                } else {
                    waits.end();
                }
                if (read) {
                    assertEquals(1000, throttle.awaitSome(1000));
                } else {
                    throttle.await(1);
                }
                assertEquals(Long.MAX_VALUE, throttle.chunk());
                assertEquals(inWait ? 1 : 0, clock.waits().size());
            }
        }
    }

    /**
     * Transfers share the list of waits: every access holds its lock, and the shutdown closes it before it takes the
     * running ones, so no wait can begin unseen in between.
     */
    @Test
    public void REL_HTTP_001_AC9_noWaitIsLostBetweenTransfersAndTheShutdown() throws Exception { // REL-HTTP-001 AC-9
        ThrottleWaits waits = new ThrottleWaits();
        TransferThrottle first = new TransferThrottle(1, time, waits);
        TransferThrottle second = new TransferThrottle(1, time, waits);
        List<String> seen = new ArrayList<>();
        Field waiting = ThrottleWaits.class.getDeclaredField("waiting");
        waiting.setAccessible(true);
        waiting.set(waits, new ArrayList<TransferThrottle>() {
            @Override
            public boolean add(TransferThrottle throttle) {
                seen.add("add " + Thread.holdsLock(waits));
                return super.add(throttle);
            }

            @Override
            public boolean remove(Object throttle) {
                seen.add("remove " + Thread.holdsLock(waits));
                return super.remove(throttle);
            }

            @Override
            public Object[] toArray() {
                seen.add("copy " + Thread.holdsLock(waits) + ", another may begin " + waits.enter(second));
                return super.toArray();
            }
        });
        assertTrue(waits.enter(first));
        waits.leave(first);
        assertTrue(waits.enter(first));
        waits.end();
        assertEquals(Arrays.asList("add true", "remove true", "add true", "copy true, another may begin false"), seen);
        assertEquals("the running one is released", Long.MAX_VALUE, first.chunk());
    }

    /**
     * Two threads that read one upload wait side by side; neither ends the limit, and a shutdown or an
     * abort ends both waits.
     */
    @Test(timeout = 60000)
    public void PERF_HTTP_001_AC4_REL_HTTP_001_AC6_AC9_twoReadersOfOneUploadKeepTheLimit() throws Exception {
        for (String end : new String[] {"shutdown", "shutdown after one left", "abort"}) {
            boolean oneLeaves = end.equals("shutdown after one left");
            CountDownLatch leave = new CountDownLatch(1);
            AtomicInteger held = new AtomicInteger();
            ThrottleWaits waits = new ThrottleWaits();
            TransferThrottle throttle = new TransferThrottle(1, new TransferTime() {
                @Override
                public long nanoTime() {
                    return 0;
                }

                @Override
                public void await(Object monitor, long nanos) throws InterruptedException {
                    held.incrementAndGet();
                    if (Thread.currentThread().getName().equals("leaves")) {
                        while (leave.getCount() > 0) {
                            monitor.wait(1);
                        }
                        throw new InterruptedException("as if its transfer ended");
                    }
                    monitor.wait(); // only a notification ends it
                }
            }, waits);
            pass(throttle, 1);
            Thread stays = new Thread(() -> throttle.await(1), "stays");
            Thread other = new Thread(() -> throttle.await(1), oneLeaves ? "leaves" : "stays too");
            for (Thread reader : new Thread[] {stays, other}) {
                int before = held.get();
                reader.setDaemon(true);
                reader.start();
                while (held.get() == before && reader.isAlive()) {
                    Thread.sleep(1);
                }
                assertTrue(reader.getName() + " waits", reader.isAlive());
            }
            assertEquals("the limit holds", 1, throttle.chunk());
            if (oneLeaves) {
                leave.countDown();
                other.join();
            }
            if (end.equals("abort")) {
                throttle.release();
            } else {
                waits.end();
            }
            stays.join(TimeUnit.SECONDS.toMillis(10));
            other.join(TimeUnit.SECONDS.toMillis(10));
            assertFalse("a reader waits on after the " + end, stays.isAlive() || other.isAlive());
        }
    }

    /** On the real clock too a wait keeps no lock: an abort and a shutdown end one of a minute at once. */
    @Test(timeout = 20000)
    public void REL_HTTP_001_AC1_AC5_AC9_aRealWaitIsEndedFromOutside() throws Exception {
        for (boolean shutdown : new boolean[] {false, true}) {
            ThrottleWaits waits = new ThrottleWaits();
            TransferThrottle throttle = new TransferThrottle(1, new TransferTime() {
                @Override
                public long nanoTime() {
                    return 0;
                }

                @Override
                public void await(Object monitor, long nanos) throws InterruptedException {
                    TransferTime.SYSTEM.await(monitor, TimeUnit.MINUTES.toNanos(1));
                }
            }, waits);
            pass(throttle, 1);
            Thread transfer = new Thread(() -> throttle.await(1), "transfer");
            transfer.setDaemon(true);
            transfer.start();
            while (transfer.getState() != Thread.State.TIMED_WAITING) {
                Thread.sleep(1);
            }
            if (shutdown) {
                waits.end();
            } else {
                throttle.release();
            }
            transfer.join();
        }
    }

    /** The shutdown meets a transfer that holds its throttle and is about to leave its wait. */
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC9_theShutdownAndAnEndingWaitDoNotBlockEachOther() throws Exception { // REL-HTTP-001 AC-9
        ThrottleWaits waits = new ThrottleWaits();
        Thread shutdown = new Thread(waits::end, "shutdown");
        shutdown.setDaemon(true);
        FakeTransferTime clock = new FakeTransferTime();
        clock.onWait = () -> {
            shutdown.start();
            while (shutdown.getState() != Thread.State.BLOCKED) {
                Thread.yield();
            }
        };
        TransferThrottle throttle = new TransferThrottle(1, clock, waits);
        Thread transfer = new Thread(() -> {
            pass(throttle, 1);
            pass(throttle, 1);
        }, "transfer");
        transfer.setDaemon(true);
        transfer.start();
        for (Thread thread : new Thread[] {transfer, shutdown}) {
            thread.join(TimeUnit.SECONDS.toMillis(10));
            assertFalse(thread.getName() + " is " + thread.getState(), thread.isAlive());
        }
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC9_aThrottleMadeDuringTheShutdownDoesNotWait() throws Exception { // REL-HTTP-001 AC-9
        http.app.listen(0);
        http.time.hold = true;
        List<TransferHarness.Exchange> made = new ArrayList<>();
        TransferHarness.Exchange first = http.get();
        first.afterWrite = () -> {
            if (first.writes.sizes.size() == 2 && made.isEmpty()) { // the release came: the shutdown runs
                TransferHarness.Exchange second = http.get();
                made.add(second);
                http.app.dispatcher().handle(second);
            }
        };
        Thread transfer = http.start(first, false, down(1000));
        http.time.awaitHeld();
        http.app.shutdown(10, TimeUnit.SECONDS);
        http.join(transfer);
        assertEquals(1000, first.recording.body.size());
        assertEquals(1000, made.get(0).recording.body.size());
        assertEquals(1, http.time.waits().size());
    }

    // REL-HTTP-001 AC-5, REL-HTTP-001 AC-9: a middleware that answers a WebSocket upgrade request, on its own path
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC5_AC9_anAnswerToAnUpgradeRequestWaitsLikeAnyOther() throws Exception {
        String[] upgrade = {"Connection", "Upgrade", "Upgrade", "websocket"};
        http.app.listen(0);
        http.time.hold = true;
        TransferHarness.Exchange aborted = http.get(upgrade);
        Thread transfer = http.start(aborted, false, down(1000));
        http.time.awaitHeld();
        assertEquals("as every transfer of the app", 1, waiting().size());
        aborted.abort();
        http.join(transfer);
        assertEquals(1, aborted.recording.body.size());
        TransferHarness.Exchange upload = http.new Exchange("GET", http.new Source(1000),
                "Connection", "Upgrade", "Upgrade", "websocket", "Content-Length", "1000");
        transfer = http.start(upload, false, up());
        http.time.awaitHeld();
        assertEquals(1, waiting().size());
        upload.abort();
        http.join(transfer);
        assertEquals(1, taken);
        TransferHarness.Exchange download = http.get(upgrade);
        transfer = http.start(download, false, down(1000));
        http.time.awaitHeld();
        http.app.shutdown(10, TimeUnit.SECONDS);
        http.join(transfer);
        assertEquals(1000, download.recording.body.size());
    }

    // REL-HTTP-001 AC-9: nothing of a throttle stays behind, however its transfer or its wait ends
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC9_noThrottleStaysRegistered() throws Exception {
        List<Integer> during = new ArrayList<>();
        http.time.onWait = () -> during.add(waiting().size());
        http.run(http.get(), down(3));
        http.run(upload(3), up());
        assertTrue(during.toString(), during.size() > 3);
        assertEquals("each is registered while it waits", Collections.singleton(1), new HashSet<>(during));
        assertNothingWaits();
        http.time.onWait = () -> Thread.currentThread().interrupt();
        http.time.takes = n -> 0;
        TransferHarness.Exchange interrupted = http.get();
        Thread transfer = http.start(interrupted, false, (req, res) -> {
            down(1000).on(req, res);
            assertTrue("the interrupt stays set", Thread.currentThread().isInterrupted());
        });
        http.join(transfer);
        assertEquals(1000, interrupted.recording.body.size());
        assertNothingWaits();
    }

    private void assertNothingWaits() {
        assertEquals(Collections.emptyList(), waiting());
    }

    /** The throttles that the app knows of now. */
    private List<?> waiting() {
        try {
            Field waits = Dispatcher.class.getDeclaredField("throttleWaits");
            waits.setAccessible(true);
            Object registry = waits.get(http.app.dispatcher());
            Field waiting = registry.getClass().getDeclaredField("waiting");
            waiting.setAccessible(true);
            return (List<?>) waiting.get(registry);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
