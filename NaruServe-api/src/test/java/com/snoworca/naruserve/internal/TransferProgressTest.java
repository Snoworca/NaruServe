package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.BodyTooLargeException;
import com.snoworca.naruserve.ProgressListener;
import com.snoworca.naruserve.testing.ClosingSource;
import com.snoworca.naruserve.testing.RecordingLogger;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.Test;

/** When a progress listener is called, with what, and what happens to its failures. */
public class TransferProgressTest {

    private final RecordingLogger log = new RecordingLogger();

    // FR-HTTP-040 AC-7: the retained dispatcher path, which serves WebSocket upgrade requests, has no HttpExecution
    @Test
    public void FR_HTTP_040_AC7_bothListenersOfTheRetainedPathLogToTheApp() {
        IOException upload = new IOException("upload");
        IOException answer = new IOException("answer");
        LegacyHttpHarness app = LegacyHttpHarness.create().logger(log).get("/x", (req, res) -> {
            req.onProgress((transferred, total) -> {
                throw upload;
            });
            res.onProgress((transferred, total) -> {
                throw answer;
            });
            assertEquals(-1, req.bodyStream().read());
            res.send("ok");
        });
        assertEquals("ok", app.send("GET", "/x").text());
        assertEquals(new HashSet<Throwable>(Arrays.asList(upload, answer)), new HashSet<>(log.errors));
    }

    @Test
    public void FR_HTTP_040_AC7_anInterruptedListenerKeepsTheInterruptOfItsThread() { // FR-HTTP-040 AC-7
        InterruptedException failure = new InterruptedException("listener");
        TransferProgress progress = new TransferProgress((transferred, total) -> {
            throw failure;
        }, -1, new FakeTransferTime(), new SafeLogger(log));
        progress.call(1);
        assertTrue(Thread.interrupted());
        assertEquals(Collections.<Throwable>singletonList(failure), log.errors);
    }

    private static final int SIZE = 60000;
    /** A tenth of a second, and so one chunk, is 5000 bytes. */
    private static final long RATE = 50000;

    private final TransferHarness http = new TransferHarness();

    private static void drain(InputStream in) throws IOException {
        byte[] b = new byte[8192];
        while (in.read(b) >= 0) {
            // to the end
        }
    }

    private static long heard(String call) {
        return Long.parseLong(call.substring(0, call.indexOf('/')));
    }

    private String last() {
        return http.calls.get(http.calls.size() - 1);
    }

    // FR-HTTP-041 AC-1: also for an answer and an upload on a thread of the app after the handler returned
    @Test
    public void FR_HTTP_041_AC1_theListenerRunsOnTheTransferringThreadAlone() throws Exception {
        for (boolean late : new boolean[] {false, true}) {
            List<Thread> threads = Collections.synchronizedList(new ArrayList<>());
            AtomicInteger inside = new AtomicInteger();
            ProgressListener listener = (transferred, total) -> {
                assertEquals("alone", 1, inside.incrementAndGet());
                threads.add(Thread.currentThread());
                inside.decrementAndGet();
            };
            TransferHarness.Exchange down = http.get();
            http.join(http.start(down, late, (req, res) -> res.throttle(RATE).onProgress(listener)
                    .stream(http.new Source(SIZE), "text/plain")));
            assertTrue(threads.size() > 2);
            assertEquals(new HashSet<>(down.writes.threads), new HashSet<>(threads));
            threads.clear();
            TransferHarness.Source upload = http.new Source(SIZE);
            http.join(http.start(http.post(upload, "Content-Length", "" + SIZE), late, (req, res) -> {
                drain(req.throttle(RATE).onProgress(listener).bodyStream());
                res.send("ok");
            }));
            assertTrue(threads.size() > 2);
            assertEquals(new HashSet<>(upload.asked.threads), new HashSet<>(threads));
        }
        assertEquals(Collections.<Throwable>emptyList(), http.log.errors);
    }

    /** Waits until {@code thread} can go no further by itself, ended, or {@code or} holds. */
    private static void awaitStop(Thread thread, BooleanSupplier or) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != Thread.State.BLOCKED && thread.getState() != Thread.State.TERMINATED
                && !or.getAsBoolean()) {
            assertTrue("" + thread.getState(), System.nanoTime() < deadline);
            Thread.yield();
        }
    }

    /**
     * Two threads that read one upload take turns, so a pause earns them one burst together and the listener runs in
     * one of them at a time.
     */
    @Test(timeout = 60000)
    public void PERF_HTTP_001_AC5_FR_HTTP_041_AC1_twoReadersOfOneUploadTakeTurns() throws Exception {
        TransferHarness.Source source = http.new Source(1000);
        Thread[] readers = new Thread[2];
        AtomicInteger reads = new AtomicInteger();
        CountDownLatch paused = new CountDownLatch(1);
        source.beforeRead = () -> {
            int read = reads.incrementAndGet();
            if (read == 1) {
                readers[1].start();
                awaitStop(readers[1], () -> reads.get() > 1);
                http.time.advance(TimeUnit.SECONDS.toNanos(2));
                paused.countDown();
            } else {
                await(paused);
            }
        };
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        http.run(http.post(source, "Content-Length", "1000"), (req, res) -> {
            InputStream in = req.throttle(1000).onProgress((transferred, total) -> {
                most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                awaitStop(readers[Thread.currentThread() == readers[0] ? 1 : 0], () -> inside.get() > 1);
                inside.decrementAndGet();
                http.listen(transferred, total);
            }).bodyStream();
            for (int i = 0; i < 2; i++) {
                readers[i] = new Thread(() -> {
                    try {
                        drain(in);
                    } catch (IOException e) {
                        throw new AssertionError(e);
                    }
                }, "reader " + i);
                readers[i].setDaemon(true);
            }
            readers[0].start();
            readers[0].join();
            readers[1].join();
            res.send("ok");
        });
        assertEquals("listeners at once", 1, most.get());
        assertEquals("1000/1000", last());
        assertEquals(1, Collections.frequency(http.calls, last()));
        Map<Long, Integer> passed = new LinkedHashMap<>();
        for (int i = 0; i < source.asked.sizes.size(); i++) {
            passed.merge(source.asked.at.get(i), source.asked.sizes.get(i), Integer::sum);
        }
        assertTrue("at one moment " + passed, Collections.max(passed.values()) <= 100);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** A listener that reads on in its last call hears nothing more. */
    @Test
    public void FR_HTTP_041_AC3_AC4_aReadInTheLastCallBringsNoOther() {
        for (String framing : new String[] {"Content-Length", "Transfer-Encoding"}) {
            http.calls.clear();
            String length = framing.equals("Content-Length") ? "100" : "chunked";
            http.run(http.post(http.new Source(100), framing, length), (req, res) -> {
                InputStream[] in = new InputStream[1];
                in[0] = req.onProgress((transferred, total) -> {
                    http.listen(transferred, total);
                    if (http.calls.size() < 5) {
                        assertEquals(-1, in[0].read());
                    }
                }).bodyStream();
                drain(in[0]);
                res.send("ok");
            });
            assertEquals(http.calls.toString(), 1, http.calls.size());
        }
        assertEquals(Collections.<Throwable>emptyList(), http.log.errors);
    }

    // FR-HTTP-041 AC-2, FR-HTTP-041 AC-3, FR-HTTP-041 AC-5: chunks of 5000 bytes pass at 0, 100, 200, ... ms
    @Test
    public void FR_HTTP_041_AC2_AC3_AC5_theListenerIsCalledEvery200MsAndOnceAtTheEnd() throws Exception {
        List<Long> at = new ArrayList<>();
        ProgressListener listener = (transferred, total) -> {
            http.listen(transferred, total);
            at.add(TimeUnit.NANOSECONDS.toMillis(http.time.nanoTime() + 1000));
        };
        List<String> expected = Arrays.asList("15000/55000", "25000/55000", "35000/55000", "45000/55000", "55000/55000");
        List<Long> times = Arrays.asList(200L, 400L, 600L, 800L, 1000L);
        http.run(http.get(), (req, res) -> res.throttle(RATE).onProgress(listener).send(new byte[55000]));
        assertEquals(expected, http.calls);
        assertEquals(times, at);

        http.calls.clear();
        at.clear();
        long start = TimeUnit.NANOSECONDS.toMillis(http.time.nanoTime() + 1000);
        http.run(http.post(http.new Source(55000), "Content-Length", "55000"), (req, res) -> {
            req.throttle(RATE).onProgress(listener);
            InputStream in = req.bodyStream();
            assertEquals("a skip counts", 5000, in.skip(5000));
            drain(in);
            res.send("ok");
        });
        assertEquals(expected, http.calls);
        for (int i = 0; i < times.size(); i++) {
            assertEquals(start + times.get(i), (long) at.get(i));
        }
    }

    @Test
    public void FR_HTTP_041_AC5_singleBytesCountToo() { // FR-HTTP-041 AC-5
        for (boolean skip : new boolean[] {true, false}) {
            http.calls.clear();
            http.run(http.post(http.new Source(3), "Content-Length", "3"), (req, res) -> {
                InputStream in = req.onProgress(http::listen).bodyStream();
                for (int i = 0; i < 3; i++) {
                    assertEquals(skip ? 1 : 0, skip ? in.skip(1) : in.read());
                }
                res.send("ok");
            });
            assertEquals(Collections.singletonList("3/3"), http.calls);
        }
    }

    /** {@code System.nanoTime} has no fixed origin and may overflow during a transfer. */
    @Test
    public void FR_HTTP_041_AC2_theIntervalSurvivesAnOverflowOfTheClock() { // FR-HTTP-041 AC-2
        http.time.advance(Long.MAX_VALUE - http.time.nanoTime() - TimeUnit.MILLISECONDS.toNanos(300));
        List<Long> at = new ArrayList<>();
        long start = http.time.nanoTime();
        http.run(http.get(), (req, res) -> res.throttle(RATE).onProgress((transferred, total) ->
                at.add(TimeUnit.NANOSECONDS.toMillis(http.time.nanoTime() - start + 1000))).send(new byte[55000]));
        assertTrue("overflowed", http.time.nanoTime() < 0);
        assertEquals(Arrays.asList(200L, 400L, 600L, 800L, 1000L), at);
    }

    @Test
    public void FR_HTTP_041_AC2_theTimeInTheListenerIsNotPartOfTheInterval() { // FR-HTTP-041 AC-2
        List<Long> at = new ArrayList<>();
        http.run(http.get(), (req, res) -> res.throttle(RATE).onProgress((transferred, total) -> {
            http.listen(transferred, total);
            at.add(http.time.nanoTime());
            http.time.advance(TimeUnit.MILLISECONDS.toNanos(150));
            at.add(http.time.nanoTime());
        }).send(new byte[SIZE]));
        assertTrue(http.calls.toString(), http.calls.size() > 3);
        for (int i = 1; i < http.calls.size() - 1; i++) {
            long since = at.get(2 * i) - at.get(2 * i - 1);
            assertTrue(since + " ns", since >= TimeUnit.MILLISECONDS.toNanos(200) - 1000);
        }
        assertEquals(SIZE + "/" + SIZE, last());
    }

    @Test
    public void FR_HTTP_041_AC2_noCallComesEarlierThan200Ms() { // FR-HTTP-041 AC-2
        for (int ms : new int[] {199, 200}) {
            http.calls.clear();
            TransferHarness.Source source = http.new Source(2 * 8192);
            AtomicInteger reads = new AtomicInteger();
            source.beforeRead = () -> {
                if (reads.incrementAndGet() == 1) {
                    http.time.advance(TimeUnit.MILLISECONDS.toNanos(ms));
                }
            };
            http.run(http.get(), (req, res) -> res.onProgress(http::listen).stream(source, "text/plain"));
            assertEquals(ms < 200 ? Collections.singletonList("16384/-1") : Arrays.asList("8192/-1", "16384/-1"),
                    http.calls);
        }
    }

    @Test
    public void FR_HTTP_041_AC3_aShortTransferGetsOnlyTheLastCall() { // FR-HTTP-041 AC-3
        http.run(http.get(), (req, res) -> res.onProgress(http::listen).stream(http.new Source(SIZE), "text/plain"));
        http.run(http.get(), (req, res) -> res.onProgress(http::listen).send(new byte[7]));
        http.run(http.get(), (req, res) -> res.onProgress(http::listen).send(""));
        assertEquals(Arrays.asList(SIZE + "/-1", "7/7", "0/0"), http.calls);
    }

    @Test
    public void FR_HTTP_041_AC4_anUploadEndsWithItsLastByteOrTheReportedEnd() { // FR-HTTP-041 AC-4
        http.run(http.post(http.new Source(100), "Content-Length", "100"), (req, res) -> {
            InputStream in = req.onProgress(http::listen).bodyStream();
            assertEquals(60, in.read(new byte[60]));
            assertEquals(Collections.emptyList(), http.calls);
            assertEquals(40, in.read(new byte[40]));
            assertEquals("at the last byte, before any end is read", Arrays.asList("100/100"), http.calls);
            drain(in);
            assertEquals(-1, in.read());
            assertEquals(0, in.skip(5));
            res.send("ok");
        });
        assertEquals(Arrays.asList("100/100"), http.calls);
        http.calls.clear();
        http.run(http.post(http.new Source(100), "Transfer-Encoding", "chunked"), (req, res) -> {
            InputStream in = req.onProgress(http::listen).bodyStream();
            assertEquals(100, in.read(new byte[100]));
            assertEquals(Collections.emptyList(), http.calls);
            assertEquals(-1, in.read());
            assertEquals(Arrays.asList("100/-1"), http.calls);
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(new byte[9]));
            res.send("ok");
        });
        assertEquals(Arrays.asList("100/-1"), http.calls);
    }

    // FR-HTTP-041 AC-5, FR-HTTP-041 AC-6: every kind of length, in every call
    @Test
    public void FR_HTTP_041_AC5_AC6_theTotalIsTheLengthOfTheBodyInEveryCall() {
        Map<String, TransferHarness.Body> answers = new LinkedHashMap<>();
        answers.put("60000/60000 send", (req, res) -> res.send(new byte[SIZE]));
        answers.put("60000/60000 file", (req, res) -> res.file(new ClosingSource(SIZE), "text/plain"));
        answers.put("60000/60000 relay", (req, res) -> res.relay(http.new Source(SIZE), SIZE));
        answers.put("60000/-1 relay of unknown length", (req, res) -> res.relay(http.new Source(SIZE), -1));
        answers.put("60000/-1 stream", (req, res) -> res.stream(http.new Source(SIZE), "text/plain"));
        answers.put("60000/-1 file of unknown length", (req, res) -> res.file(new ClosingSource(-1, SIZE), "text/plain"));
        for (Map.Entry<String, TransferHarness.Body> answer : answers.entrySet()) {
            http.run(http.get(), (req, res) -> {
                res.throttle(RATE).onProgress(http::listen);
                answer.getValue().on(req, res);
            });
            assertCalls(answer.getKey());
        }
        TransferHarness.Exchange range = http.run(http.get("Range", "bytes=1000-50999"), (req, res) ->
                res.throttle(RATE).onProgress(http::listen).file(new ClosingSource(SIZE), "text/plain"));
        assertEquals(206, range.recording.status);
        assertCalls("50000/50000 range");
        for (String[] framing : new String[][] {{"Content-Length", "" + SIZE}, {"Transfer-Encoding", "chunked"}}) {
            http.run(http.post(http.new Source(SIZE), framing), (req, res) -> {
                drain(req.throttle(RATE).onProgress(http::listen).bodyStream());
                res.send("ok");
            });
            assertCalls((framing[1].equals("chunked") ? "60000/-1 " : "60000/60000 ") + framing[1]);
        }
    }

    /** The last call is the first word of {@code expected}, all have its total, and the count grows to it. */
    private void assertCalls(String expected) {
        String end = expected.substring(0, expected.indexOf(' '));
        assertTrue(expected + " " + http.calls, http.calls.size() > 3);
        assertEquals(expected, end, last());
        long before = 0;
        for (String call : http.calls) {
            assertTrue(expected + " " + http.calls, heard(call) > before);
            assertEquals(expected, end.substring(end.indexOf('/')), call.substring(call.indexOf('/')));
            before = heard(call);
        }
        http.calls.clear();
    }

    /** As the guides say (OPS-DX-015): an empty body is a whole transfer, unlike none by method or status. */
    @Test
    public void FR_HTTP_041_AC3_AC6_anEmptyBodyIsReportedOnce() {
        http.run(http.get(), (req, res) -> res.onProgress(http::listen).end());
        http.run(http.get(), (req, res) -> res.onProgress(http::listen).redirect("/other"));
        http.run(http.get(), (req, res) -> res.onProgress(http::listen).stream(http.new Source(0), "text/plain"));
        for (TransferHarness.Exchange upload : new TransferHarness.Exchange[] {http.get(),
            http.post(http.new Source(0), "Content-Length", "0"),
            http.post(http.new Source(0), "Transfer-Encoding", "chunked")}) {
            http.run(upload, (req, res) -> {
                drain(req.onProgress(http::listen).bodyStream());
                res.send("ok");
            });
        }
        assertEquals(Arrays.asList("0/0", "0/0", "0/-1", "0/-1", "0/0", "0/-1"), http.calls);
    }

    @Test
    public void FR_HTTP_041_AC7_aResponseWithoutABodyCallsNoListener() { // FR-HTTP-041 AC-7
        for (TransferHarness.Body send : Arrays.<TransferHarness.Body>asList((req, res) -> res.send("text"),
                (req, res) -> res.stream(http.new Source(SIZE), "text/plain"),
                (req, res) -> res.file(new ClosingSource(SIZE), "text/plain"))) {
            http.run(http.new Exchange("HEAD", null), (req, res) -> {
                res.onProgress(http::listen);
                send.on(req, res);
            });
            for (int status : new int[] {204, 304}) {
                assertEquals(status, http.run(http.get(), (req, res) -> {
                    res.status(status).onProgress(http::listen);
                    res.stream(http.new Source(SIZE), "text/plain");
                }).recording.status);
            }
        }
        assertEquals(Collections.emptyList(), http.calls);
    }

    // FR-HTTP-041 AC-8: the end comes at 250 ms or later, when a call is due; 15000 bytes were heard at 200 ms
    @Test
    public void FR_HTTP_041_AC8_noCallFollowsABrokenResponse() throws Exception {
        for (boolean late : new boolean[] {false, true}) {
            for (Throwable failure : new Throwable[] {new IOException("x"), new IllegalStateException("x"),
                new AssertionError("x")}) {
                ClosingSource source = new ClosingSource(SIZE);
                source.readFailure = failure;
                source.failAt = 20000;
                AtomicInteger reads = new AtomicInteger();
                source.onRead = () -> {
                    if (reads.incrementAndGet() == 9) { // the one that fails
                        http.time.advance(TimeUnit.SECONDS.toNanos(1));
                    }
                };
                broken(http.get(), late, (req, res) -> res.file(source, "text/plain"));
                assertHeardOnce("read " + failure + late);

                TransferHarness.Exchange write = http.get();
                write.beforeWrite = () -> {
                    if (write.writes.sum() >= 20000) {
                        http.time.advance(TimeUnit.SECONDS.toNanos(1));
                        TransferProgressTest.<RuntimeException>raise(failure);
                    }
                };
                broken(write, late, (req, res) -> res.send(new byte[SIZE]));
                assertHeardOnce("write " + failure + late);
            }
            TransferHarness.Exchange aborted = http.get();
            aborted.afterWrite = () -> {
                if (aborted.writes.sum() == 20000) {
                    http.time.advance(TimeUnit.SECONDS.toNanos(1));
                    http.response.abort(null);
                }
            };
            broken(aborted, late, (req, res) -> res.send(new byte[SIZE]));
            assertHeardOnce("abort during a write");

            TransferHarness.Exchange atTheEnd = http.get();
            atTheEnd.afterWrite = () -> {
                if (atTheEnd.writes.sum() == 20000) {
                    http.response.abort(null);
                }
            };
            broken(atTheEnd, late, (req, res) -> res.send(new byte[20000]));
            assertHeardOnce("abort during the last write");
        }
    }

    private void broken(TransferHarness.Exchange ex, boolean late, TransferHarness.Body send) {
        try {
            http.run(ex, late, (req, res) -> {
                res.throttle(RATE).onProgress(http::listen);
                send.on(req, res);
            });
        } catch (AssertionError expected) {
            // an Error of the source or the exchange passes the core
        }
        assertEquals(ResponseState.ABORTED, ((DefaultResponse) http.response).state());
    }

    private void assertHeardOnce(String when) {
        assertEquals(when, Collections.singletonList(15000L), heardCounts());
        http.calls.clear();
    }

    private List<Long> heardCounts() {
        List<Long> counts = new ArrayList<>();
        for (String call : http.calls) {
            counts.add(heard(call));
        }
        return counts;
    }

    @Test
    public void FR_HTTP_041_AC8_noCallFollowsABrokenUpload() { // FR-HTTP-041 AC-8
        Map<String, Runnable> ends = new LinkedHashMap<>();
        ends.put("abort by the app", () -> http.response.abort(null));
        ends.put("read failure", () -> TransferProgressTest.<RuntimeException>raise(new IOException("x")));
        ends.put("closed", () -> {
            try {
                stream.close();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
        for (String framing : new String[] {"Content-Length", "Transfer-Encoding"}) {
            for (Map.Entry<String, Runnable> end : ends.entrySet()) {
                for (int size : new int[] {20000, SIZE}) { // the last chunk of the body, and one in it
                    TransferHarness.Source source = http.new Source(size);
                    source.beforeRead = () -> {
                        if (source.asked.sizes.size() == 5) { // 15000 bytes, a call at 200 ms
                            http.time.advance(TimeUnit.SECONDS.toNanos(1));
                            end.getValue().run();
                        }
                    };
                    String length = framing.equals("Content-Length") ? "" + size : "chunked";
                    http.run(http.post(source, framing, length), (req, res) -> {
                        stream = req.throttle(RATE).onProgress(http::listen).bodyStream();
                        try {
                            drain(stream);
                        } catch (IOException expected) {
                            // the end under test
                        }
                    });
                    assertHeardOnce(end.getKey() + " " + framing + " " + size);
                }
            }
        }
        http.run(http.post(http.new Source(SIZE), "Transfer-Encoding", "chunked"), (req, res) -> {
            InputStream in = req.throttle(RATE).onProgress(http::listen).bodyStream(20000);
            try {
                drain(in);
                fail("past the limit");
            } catch (BodyTooLargeException expected) {
                res.send("ok");
            }
        });
        assertHeardOnce("too large");
    }

    /** The input recovers after a failure and the app reads on: the transfer broke all the same. */
    @Test
    public void FR_HTTP_041_AC8_noCallFollowsAFailureThatTheAppSurvives() { // FR-HTTP-041 AC-8
        Throwable[] failures = {new IOException("x"), new IllegalStateException("x"), new AssertionError("x")};
        for (String framing : new String[] {"Content-Length", "Transfer-Encoding"}) {
            for (int way = 0; way < 3; way++) {
                for (Throwable failure : failures) {
                    int how = way;
                    TransferHarness.Source source = http.new Source(100);
                    source.beforeRead = () -> {
                        if (source.asked.sizes.size() == 1) {
                            source.asked.add(0, 0);
                            TransferProgressTest.<RuntimeException>raise(failure);
                        }
                    };
                    String length = framing.equals("Content-Length") ? "100" : "chunked";
                    http.run(http.post(source, framing, length), (req, res) -> {
                        InputStream in = req.onProgress(http::listen).bodyStream();
                        assertEquals(10, in.read(new byte[10]));
                        try {
                            long n = how == 0 ? in.read(new byte[10]) : how == 1 ? in.read() : in.skip(10);
                            throw new AssertionError("no failure but " + n);
                        } catch (Throwable expected) {
                            assertSame(failure, expected);
                        }
                        http.time.advance(TimeUnit.SECONDS.toNanos(1));
                        drain(in);
                        res.send("ok");
                    });
                    assertEquals(framing + " " + way, Collections.emptyList(), http.calls);
                }
            }
        }
    }

    /** The answer completes and the request is cleaned up while a read runs. */
    @Test
    public void FR_HTTP_041_AC8_noCallFollowsTheCleanupOfTheRequest() { // FR-HTTP-041 AC-8
        TransferHarness.Source source = http.new Source(20000);
        source.beforeRead = () -> {
            if (source.asked.sizes.size() == 1) {
                http.time.advance(TimeUnit.SECONDS.toNanos(1));
                http.response.send("done");
                assertEquals(1, source.closes);
            }
        };
        http.run(http.post(source, "Content-Length", "20000"), true, (req, res) -> {
            InputStream in = req.onProgress(http::listen).bodyStream();
            try {
                drain(in);
                fail("read past the cleanup");
            } catch (IOException expected) {
                // the stream is closed
            }
        });
        assertEquals(Collections.emptyList(), http.calls);
    }

    private volatile InputStream stream;

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void raise(Throwable failure) throws T {
        throw (T) failure;
    }

    // FR-HTTP-041 AC-9, FR-HTTP-041 AC-10: a listener that fails on every call, in the handler and after it
    @Test
    public void FR_HTTP_041_AC9_AC10_aFailingListenerIsLoggedOnceAndHarmsNothing() {
        for (Throwable failure : new Throwable[] {new IOException("x"), new Exception("x"),
            new IllegalStateException("x")}) {
            ProgressListener failing = (transferred, total) -> {
                http.listen(transferred, total);
                TransferProgressTest.<RuntimeException>raise(failure);
            };
            for (boolean late : new boolean[] {false, true}) {
                ClosingSource source = new ClosingSource(SIZE);
                TransferHarness.Exchange ex = http.get();
                http.run(ex, late, (req, res) -> res.throttle(RATE).onProgress(failing).file(source, "text/plain"));
                assertEquals(200, ex.recording.status);
                assertEquals(SIZE, ex.recording.body.size());
                assertEquals(ResponseState.COMPLETED, ((DefaultResponse) http.response).state());
                assertEquals(1, ex.recording.finishes.get());
                assertEquals(Arrays.asList("open(0)", "read", "stream.close", "source.close"), source.events());
                assertEquals("the request is cleaned up", 1, ex.input.closes.get());
                assertAllCallsAndOneLogEntry(failure);
            }
            TransferHarness.Source upload = http.new Source(SIZE);
            http.run(http.post(upload, "Content-Length", "" + SIZE), (req, res) -> {
                drain(req.throttle(RATE).onProgress(failing).bodyStream());
                res.send("ok");
            });
            assertEquals(1, upload.closes);
            assertAllCallsAndOneLogEntry(failure);
        }
    }

    private void assertAllCallsAndOneLogEntry(Throwable failure) {
        assertEquals(Arrays.asList(15000L, 25000L, 35000L, 45000L, 55000L, 60000L), heardCounts());
        assertEquals(Collections.singletonList(failure), http.log.errors);
        http.calls.clear();
        http.log.errors.clear();
    }
}
