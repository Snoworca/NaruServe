package com.snoworca.naruserve;

import static com.snoworca.naruserve.ContentSourceApiTest.content;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.internal.DefaultResponse;
import com.snoworca.naruserve.internal.DefaultRestApp;
import com.snoworca.naruserve.internal.ResponseState;
import com.snoworca.naruserve.testing.ClosingSource;
import com.snoworca.naruserve.testing.HelperThreads;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingExchange;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import com.snoworca.naruserve.testing.TestApp;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;

/** Who closes a ContentSource and its stream, and when: once each, the stream first, on every way out of a response. */
public class ContentSourceCloseTest {

    private static final String TYPE = "application/octet-stream";
    private static final int SIZE = 20000;
    private static final List<String> READ_AND_CLOSED =
            Arrays.asList("open(0)", "read", "stream.close", "source.close");
    private static final List<String> OPENED_AND_CLOSED = Arrays.asList("open(0)", "stream.close", "source.close");
    private static final List<String> CLOSED = Collections.singletonList("source.close");
    private static final String[] FILE_HEADERS = {"ETag", "Last-Modified", "Accept-Ranges", "Content-Range",
        "Content-Disposition"};

    @Rule
    public final HelperThreads threads = new HelperThreads();

    private final RecordingLogger log = new RecordingLogger();
    private final AtomicReference<Response> response = new AtomicReference<>();

    private interface Answer {
        void on(Response res) throws Exception;
    }

    private static Answer file(ContentSource source) {
        return res -> res.file(source, TYPE);
    }

    /** One request handled by {@code answer} on this thread; what the dispatcher throws is ignored. */
    private RecordingExchange handle(RecordingExchange ex, Answer answer) {
        DefaultRestApp app = (DefaultRestApp) RestApp.builder().httpAdapter(new InMemoryHttpAdapter())
                .jsonCodec(new StubJsonCodec()).logger(log).build();
        app.get("/s", (req, res, next) -> {
            response.set(res);
            answer.on(res);
        });
        app.freeze();
        try {
            app.dispatcher().handle(ex);
        } catch (Error thrownByTheTest) {
            // an Error of the source or of the handler passes the dispatcher
        }
        return ex;
    }

    private RecordingExchange get(Answer answer, String... headers) {
        return handle(new RecordingExchange("GET", "/s", headers), answer);
    }

    private ResponseState state() {
        return ((DefaultResponse) response.get()).state();
    }

    private void onThread(HelperThreads.Task task) {
        threads.run("content-source-close", task);
    }

    @Test
    public void REL_STATIC_001_AC1_aCompleteBodyClosesTheStreamAndThenTheSource() { // REL-STATIC-001 AC-1
        ClosingSource whole = new ClosingSource(SIZE);
        RecordingExchange ok = get(file(whole));
        assertEquals(200, ok.status);
        assertArrayEquals(content(0, SIZE), ok.body.toByteArray());
        assertEquals(READ_AND_CLOSED, whole.events());

        ClosingSource part = new ClosingSource(SIZE);
        RecordingExchange partial = get(res -> res.download(part, "a.bin"), "Range", "bytes=5-9000");
        assertEquals(206, partial.status);
        assertArrayEquals(content(5, 9001), partial.body.toByteArray());
        assertEquals(Arrays.asList("open(5)", "read", "stream.close", "source.close"), part.events());

        ClosingSource unknown = new ClosingSource(-1, SIZE);
        assertEquals(SIZE, get(file(unknown)).body.size());
        assertEquals(READ_AND_CLOSED, unknown.events());
    }

    @Test
    public void REL_STATIC_001_AC1_aCopyAfterTheHandlerReturnedClosesOnceToo() { // REL-STATIC-001 AC-1
        ClosingSource inHandler = new ClosingSource(SIZE);
        AtomicReference<List<String>> beforeReturn = new AtomicReference<>();
        get(res -> {
            res.file(inHandler, TYPE);
            beforeReturn.set(inHandler.events());
        });
        assertEquals("the copy waits for the handler", Collections.singletonList("open(0)"), beforeReturn.get());
        assertEquals(READ_AND_CLOSED, inHandler.events());

        for (String[] headers : new String[][] {{}, {"Range", "bytes=0-9"}}) {
            ClosingSource late = new ClosingSource(SIZE);
            RecordingExchange ex = get(res -> { }, headers);
            onThread(() -> response.get().file(late, TYPE));
            assertEquals(headers.length == 0 ? 200 : 206, ex.status);
            assertEquals(1, ex.finishes.get());
            assertEquals(READ_AND_CLOSED, late.events());
        }
    }

    @Test
    public void REL_STATIC_001_AC2_aDisconnectAndAnAbortCloseOnce() { // REL-STATIC-001 AC-2
        ClosingSource gone = new ClosingSource(SIZE);
        RecordingExchange disconnected = new RecordingExchange("GET", "/s");
        disconnected.failWriteAfter = 8192;
        handle(disconnected, file(gone));
        assertEquals(ResponseState.ABORTED, state());
        assertEquals(READ_AND_CLOSED, gone.events());

        ClosingSource aborted = new ClosingSource(SIZE);
        RecordingExchange during = new RecordingExchange("GET", "/s");
        AtomicReference<List<String>> atAbort = new AtomicReference<>();
        aborted.onRead = () -> onThread(() -> {
            response.get().abort(null);
            atAbort.compareAndSet(null, aborted.events());
        });
        handle(during, file(aborted));
        assertEquals("a running read keeps its stream", Arrays.asList("open(0)", "read"), atAbort.get());
        assertEquals(1, during.aborts.get());
        assertEquals(READ_AND_CLOSED, aborted.events());

        ClosingSource beforeCopy = new ClosingSource(SIZE);
        get(res -> {
            res.file(beforeCopy, TYPE);
            onThread(() -> res.abort(null));
            res.abort(null);
        });
        assertEquals(OPENED_AND_CLOSED, beforeCopy.events());

        ClosingSource atCommit = new ClosingSource(SIZE);
        RecordingExchange committing = new RecordingExchange("GET", "/s");
        committing.onCommit = () -> onThread(() -> response.get().abort(null));
        handle(committing, file(atCommit));
        assertEquals(OPENED_AND_CLOSED, atCommit.events());
    }

    @Test
    public void REL_STATIC_001_AC2_anAbortThatFailsInTheAdapterClosesOnce() { // REL-STATIC-001 AC-2
        for (Runnable failure : new Runnable[] {
            () -> {
                throw new IllegalStateException("adapter abort");
            },
            () -> {
                throw new AssertionError("adapter abort");
            }}) {
            ClosingSource source = new ClosingSource(SIZE);
            RecordingExchange ex = new RecordingExchange("GET", "/s");
            ex.onAbort = failure;
            AtomicReference<List<String>> afterAbort = new AtomicReference<>();
            handle(ex, res -> {
                res.file(source, TYPE);
                try {
                    res.abort(null);
                } catch (IllegalStateException | AssertionError expected) {
                    // whether abort passes it on is not what this test is about
                }
                afterAbort.set(source.events());
            });
            assertEquals(1, ex.aborts.get());
            assertEquals("closed by the abort itself", OPENED_AND_CLOSED, afterAbort.get());
            assertEquals(OPENED_AND_CLOSED, source.events());
        }
    }

    @Test(timeout = 60000)
    public void REL_STATIC_001_AC2_anAbortRacingTheEndOfTheCopyClosesOnce() throws Exception { // REL-STATIC-001 AC-2
        for (int i = 0; i < 300; i++) {
            ClosingSource source = new ClosingSource(100);
            CountDownLatch copying = new CountDownLatch(1);
            source.onRead = copying::countDown;
            Thread aborter = new Thread(() -> {
                try {
                    copying.await();
                } catch (InterruptedException e) {
                    return;
                }
                response.get().abort(null);
            }, "content-source-abort");
            aborter.start();
            get(file(source));
            aborter.join();
            assertEquals("run " + i, READ_AND_CLOSED, source.events());
        }
    }

    @Test(timeout = 30000)
    public void REL_STATIC_001_AC2_aForcedShutdownClosesOnce() throws Exception { // REL-STATIC-001 AC-2
        InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
        TestApp t = TestApp.create(adapter);
        ClosingSource source = new ClosingSource(SIZE);
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        source.onRead = () -> {
            reading.countDown();
            try {
                stopped.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        t.app().get("/s", (req, res) -> {
            res.onAbort(stopped::countDown);
            res.file(source, TYPE);
        });
        t.start();
        Future<ClientResponse> answer = adapter.submit(ClientRequest.of("GET", "/s"));
        assertTrue(reading.await(10, TimeUnit.SECONDS));
        t.app().shutdown(50, TimeUnit.MILLISECONDS);
        assertTrue(answer.get(10, TimeUnit.SECONDS).abnormallyClosed());
        assertEquals(READ_AND_CLOSED, source.eventsOnceClosed());
    }

    @Test
    public void REL_STATIC_001_AC3_aFailingReadAbortsAndClosesOnce() { // REL-STATIC-001 AC-3
        Throwable[] failures = {new IOException("read"), new IllegalStateException("read"), new AssertionError("read")};
        for (Throwable failure : failures) {
            for (long failAt : new long[] {0, 8192}) {
                for (long length : new long[] {SIZE, -1}) {
                    ClosingSource source = new ClosingSource(length, SIZE);
                    source.readFailure = failure;
                    source.failAt = failAt;
                    RecordingExchange ex = get(file(source));
                    assertEquals(failure.toString(), ResponseState.ABORTED, state());
                    assertEquals(failure.toString(), 1, ex.aborts.get());
                    assertEquals(failure.toString(), 0, ex.finishes.get());
                    assertEquals(failure.toString(), READ_AND_CLOSED, source.events());
                }
            }
        }
    }

    /** Where an answer with a body can break; each step gets the failure to throw. */
    private enum Broken {
        OPEN, COMMIT, READ, WRITE, FINISH, STREAM_CLOSE, SOURCE_CLOSE;

        void in(ClosingSource source, RecordingExchange ex, Throwable failure) {
            Runnable thrower = () -> {
                if (failure instanceof Error) {
                    throw (Error) failure;
                }
                throw (RuntimeException) failure;
            };
            switch (this) {
                case OPEN:
                    source.openFailure = failure;
                    break;
                case COMMIT:
                    ex.onCommit = thrower;
                    break;
                case READ:
                    source.readFailure = failure;
                    break;
                case WRITE:
                    ex.onWrite = thrower;
                    break;
                case FINISH:
                    ex.finishFailure = new IOException(failure);
                    break;
                case STREAM_CLOSE:
                    source.streamCloseFailure = failure;
                    break;
                default:
                    source.closeFailure = failure;
            }
        }

        /**
         * Whether a call after the handler returned throws {@code failure}: a failing open always does, a failing
         * commit, read or write only with an Error, and what fails once the body is out is never thrown.
         */
        boolean reachesTheCaller(Throwable failure) {
            return this == OPEN || failure instanceof Error && (this == COMMIT || this == READ || this == WRITE);
        }
    }

    // REL-STATIC-001 AC-2, REL-STATIC-001 AC-3, REL-STATIC-001 AC-8: every step, for a call in the handler and for a call
    // on another thread after the handler returned
    @Test
    public void REL_STATIC_001_AC3_everyBrokenStepClosesOnceInTheHandlerAndAfterIt() {
        for (Broken step : Broken.values()) {
            for (Throwable failure : new Throwable[] {new IllegalStateException("step"), new AssertionError("step")}) {
                for (boolean late : new boolean[] {false, true}) {
                    String name = step + " " + failure + (late ? " late" : " in the handler");
                    ClosingSource source = new ClosingSource(SIZE);
                    RecordingExchange ex = new RecordingExchange("GET", "/s");
                    step.in(source, ex, failure);
                    if (late) {
                        handle(ex, res -> { });
                        AtomicReference<Throwable> thrown = new AtomicReference<>();
                        onThread(() -> {
                            try {
                                response.get().file(source, TYPE);
                            } catch (IllegalStateException | AssertionError e) {
                                thrown.set(e);
                            }
                        });
                        assertSame(name, step.reachesTheCaller(failure) ? failure : null, thrown.get());
                    } else {
                        handle(ex, file(source));
                    }
                    List<String> closes = new ArrayList<>(source.events());
                    closes.removeAll(Arrays.asList("open(0)", "read"));
                    assertEquals(name, step == Broken.OPEN ? CLOSED : Arrays.asList("stream.close", "source.close"), closes);
                    if (step == Broken.COMMIT || step == Broken.READ || step == Broken.WRITE) {
                        assertEquals(name, ResponseState.ABORTED, state());
                        assertEquals(name, 1, ex.aborts.get());
                    }
                }
            }
        }
    }

    @Test
    public void REL_STATIC_001_AC4_anAnswerWithoutTheBodyClosesTheUnopenedSource() { // REL-STATIC-001 AC-4
        String[][] requests = {{"HEAD", "200"}, {"HEAD", "200", "Range", "bytes=0-9"},
            {"GET", "304", "If-None-Match", ClosingSource.TAG}, {"HEAD", "304", "If-None-Match", "*"},
            {"GET", "304", "If-Modified-Since", ClosingSource.LAST_MODIFIED}, {"GET", "416", "Range", "bytes=20000-"}};
        for (String[] q : requests) {
            for (boolean download : new boolean[] {false, true}) {
                String label = Arrays.toString(q) + download;
                ClosingSource source = new ClosingSource(SIZE);
                RecordingExchange ex = handle(
                        new RecordingExchange(q[0], "/s", Arrays.copyOfRange(q, 2, q.length)),
                        download ? res -> res.download(source, "a.bin") : file(source));
                assertEquals(label, q[1], String.valueOf(ex.status));
                assertEquals(label, 1, ex.finishes.get());
                assertEquals(label, CLOSED, source.events());
            }
        }
    }

    /** What {@code call} throws in a handler that then answers itself, on a response in the state {@code before} left. */
    private Throwable thrownBy(Answer before, Answer call) {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        get(res -> {
            before.on(res);
            try {
                call.on(res);
            } catch (Throwable e) {
                thrown.set(e);
            }
            if (!res.isCommitted()) {
                res.send("refused");
            }
        });
        assertNotNull("not refused", thrown.get());
        return thrown.get();
    }

    private void assertRefused(Class<?> expected, ClosingSource source, Answer before, Answer call) {
        assertEquals(expected, thrownBy(before, call).getClass());
        assertEquals(CLOSED, source.events());
    }

    @Test
    public void REL_STATIC_001_AC5_aRefusedCallClosesTheSource() { // REL-STATIC-001 AC-5
        Answer fresh = res -> { };
        for (Answer before : Arrays.<Answer>asList(res -> res.send("done"), res -> res.stream(
                new java.io.ByteArrayInputStream(new byte[1]), TYPE), res -> res.abort(null))) {
            ClosingSource file = new ClosingSource(SIZE);
            assertRefused(IllegalStateException.class, file, before, file(file));
            ClosingSource download = new ClosingSource(SIZE);
            assertRefused(IllegalStateException.class, download, before, res -> res.download(download, "a.bin"));
        }
        ClosingSource noType = new ClosingSource(SIZE);
        assertRefused(NullPointerException.class, noType, fresh, res -> res.file(noType, null));
        ClosingSource noName = new ClosingSource(SIZE);
        assertRefused(NullPointerException.class, noName, fresh, res -> res.download(noName, null));
        ClosingSource badType = new ClosingSource(SIZE);
        assertRefused(IllegalArgumentException.class, badType, fresh, res -> res.file(badType, "a\r\nb"));
        ClosingSource badLength = new ClosingSource(-2);
        assertRefused(IllegalArgumentException.class, badLength, fresh, file(badLength));
        assertEquals(NullPointerException.class, thrownBy(fresh, res -> res.file(null, TYPE)).getClass());
    }

    /** A source whose {@code method} fails with {@code failure}, or reports a value that is not valid without one. */
    private static ClosingSource metadata(String method, @Nullable Throwable failure) {
        return new ClosingSource(SIZE) {
            private boolean fails(String name) {
                if (name.equals(method)) {
                    if (failure instanceof Error) {
                        throw (Error) failure;
                    }
                    if (failure != null) {
                        throw (RuntimeException) failure;
                    }
                    return true;
                }
                return false;
            }

            @Override
            public long length() {
                return fails("length") ? -2 : super.length();
            }

            @Override
            public long lastModified() {
                return fails("lastModified") ? -2 : super.lastModified();
            }

            @Override
            public @Nullable String etag() {
                return fails("etag") ? "v1" : super.etag();
            }
        };
    }

    @Test
    public void REL_STATIC_001_AC5_badMetadataClosesTheSource() { // REL-STATIC-001 AC-5
        for (String method : new String[] {"length", "lastModified", "etag"}) {
            ClosingSource invalid = metadata(method, null);
            assertRefused(IllegalArgumentException.class, invalid, res -> { }, file(invalid));
            for (Throwable failure : new Throwable[] {new IllegalStateException(method), new AssertionError(method)}) {
                for (boolean download : new boolean[] {false, true}) {
                    ClosingSource failing = metadata(method, failure);
                    assertSame(failure, thrownBy(res -> { },
                            download ? res -> res.download(failing, "a.bin") : file(failing)));
                    assertEquals(CLOSED, failing.events());
                }
            }
        }
    }

    @Test
    public void REL_STATIC_001_AC5_anOpenThatThrowsOrReturnsNullClosesTheSource() { // REL-STATIC-001 AC-5
        List<String> opened = Arrays.asList("open(0)", "source.close");
        for (Throwable failure : new Throwable[] {new IllegalStateException("open"), new AssertionError("open")}) {
            ClosingSource failing = new ClosingSource(SIZE);
            failing.openFailure = failure;
            assertSame(failure, thrownBy(res -> { }, file(failing)));
            assertEquals(opened, failing.events());
        }
        ClosingSource unanswered = new ClosingSource(SIZE);
        unanswered.openFailure = new IllegalStateException("open");
        RecordingExchange ex = get(res -> res.header("ETag", ClosingSource.TAG).file(unanswered, TYPE));
        assertEquals(500, ex.status);
        assertEquals("the 500 is not the content", Collections.emptyList(), ex.committed("ETag"));
        ClosingSource nothing = new ClosingSource(SIZE);
        nothing.openNull = true;
        assertEquals(NullPointerException.class, thrownBy(res -> { }, file(nothing)).getClass());
        assertEquals(opened, nothing.events());

        // another thread ends the response while the source is opened
        ClosingSource overtaken = new ClosingSource(SIZE);
        overtaken.onOpen = () -> onThread(() -> response.get().send("first"));
        assertEquals(IllegalStateException.class, thrownBy(res -> { }, file(overtaken)).getClass());
        assertEquals(OPENED_AND_CLOSED, overtaken.events());
    }

    @Test
    public void REL_STATIC_001_AC6_aFailingOpenIs404Or500WithoutTheFileHeaders() { // REL-STATIC-001 AC-6
        for (boolean handled : new boolean[] {false, true}) {
            for (IOException failure : new IOException[] {new FileNotFoundException("gone"), new IOException("broken")}) {
                int status = failure instanceof FileNotFoundException ? 404 : 500;
                ClosingSource source = new ClosingSource(SIZE);
                source.openFailure = failure;
                AtomicReference<Throwable> seen = new AtomicReference<>();
                TestApp t = TestApp.create();
                t.app().get("/s", (req, res) -> {
                    res.header("ETag", ClosingSource.TAG); // what the app says about the content goes too
                    res.download(source, "a.bin");
                });
                t.app().onError((error, req, res) -> {
                    seen.set(error);
                    if (handled) {
                        res.status(((HttpException) error).status()).send("handled");
                    }
                });
                ClientResponse r = t.send("GET", "/s", "Range", "bytes=0-9");
                assertEquals(status, r.status());
                assertEquals(status, ((HttpException) seen.get()).status());
                assertSame(failure, seen.get().getCause());
                for (String header : FILE_HEADERS) {
                    assertNull(header, r.header(header));
                }
                assertEquals(Arrays.asList("open(0)", "source.close"), source.events());
            }
        }
    }

    @Test
    public void REL_STATIC_001_AC6_aDispositionOfTheAppGoesWithTheFailedFile() { // REL-STATIC-001 AC-6
        for (IOException failure : new IOException[] {new FileNotFoundException("gone"), new IOException("broken")}) {
            ClosingSource source = new ClosingSource(SIZE);
            source.openFailure = failure;
            RecordingExchange ex = get(res -> {
                res.header("Content-Disposition", "attachment; filename=\"a.bin\""); // an error page is not that file
                res.header("X-App", "kept");
                res.file(source, TYPE);
            });
            assertEquals(failure instanceof FileNotFoundException ? 404 : 500, ex.status);
            assertEquals(Collections.emptyList(), ex.committed("Content-Disposition"));
            assertEquals(Collections.singletonList("kept"), ex.committed("X-App"));
        }
    }

    @Test
    public void REL_STATIC_001_AC7_aHandlerThatThrowsAfterTheCallClosesOnce() { // REL-STATIC-001 AC-7
        for (Throwable failure : new Throwable[] {new IOException("late"), new IllegalStateException("late"),
            new AssertionError("late")}) {
            ClosingSource source = new ClosingSource(SIZE);
            RecordingExchange ex = get(res -> {
                res.file(source, TYPE);
                if (failure instanceof Error) {
                    throw (Error) failure;
                }
                throw (Exception) failure;
            });
            assertEquals(failure.toString(), 1, ex.aborts.get());
            assertEquals(failure.toString(), OPENED_AND_CLOSED, source.events());
        }
    }

    @Test
    public void REL_STATIC_001_AC8_aFailingCloseIsLoggedAndChangesNothing() { // REL-STATIC-001 AC-8
        String[][] requests = {{"GET", "200"}, {"GET", "206", "Range", "bytes=0-9"}, {"HEAD", "200"},
            {"GET", "304", "If-None-Match", "*"}, {"GET", "416", "Range", "bytes=20000-"}};
        for (Throwable[] failures : new Throwable[][] {{new IOException("stream"), new IOException("source")},
            {new IllegalStateException("stream"), new IllegalStateException("source")},
            {new AssertionError("stream"), new AssertionError("source")}}) {
            for (String[] q : requests) {
                String label = failures[0] + " " + Arrays.toString(q);
                String[] headers = Arrays.copyOfRange(q, 2, q.length);
                RecordingExchange expected = handle(new RecordingExchange(q[0], "/s", headers),
                        file(new ClosingSource(SIZE)));
                log.errors.clear();
                ClosingSource source = new ClosingSource(SIZE);
                source.streamCloseFailure = failures[0];
                source.closeFailure = failures[1];
                RecordingExchange ex = handle(new RecordingExchange(q[0], "/s", headers), file(source));
                assertEquals(label, q[1], String.valueOf(ex.status));
                assertEquals(label, withoutRequestId(expected), withoutRequestId(ex));
                assertEquals(label, 1, ex.finishes.get());
                assertEquals(label, 0, ex.aborts.get());
                assertEquals(label, ResponseState.COMPLETED, state());
                boolean opened = q[0].equals("GET") && q[1].startsWith("20");
                assertEquals(label, opened ? READ_AND_CLOSED : CLOSED, source.events());
                assertEquals(label, opened ? Arrays.asList(failures) : Collections.singletonList(failures[1]),
                        log.errors);
            }
        }
    }

    private static String withoutRequestId(RecordingExchange ex) {
        return (ex.headers + ex.body.toString()).replaceAll("\"requestId\":\"[^\"]*\"", "");
    }

    @Test
    public void REL_STATIC_001_AC8_aFailingCloseHidesNoOtherFailure() { // REL-STATIC-001 AC-8
        IllegalStateException close = new IllegalStateException("close");
        ClosingSource refused = new ClosingSource(-2);
        refused.closeFailure = close;
        assertEquals(IllegalArgumentException.class, thrownBy(res -> { }, file(refused)).getClass());
        ClosingSource unopened = new ClosingSource(SIZE);
        unopened.openFailure = new FileNotFoundException("gone");
        unopened.closeFailure = close;
        assertEquals(404, ((HttpException) thrownBy(res -> { }, file(unopened))).status());
        assertEquals(Arrays.asList(close, close), log.errors);
    }

    @Test
    public void REL_STATIC_001_AC9_aShortStreamAborts() { // REL-STATIC-001 AC-9
        for (String[] headers : new String[][] {{}, {"Range", "bytes=10-19999"}}) {
            ClosingSource source = new ClosingSource(SIZE, SIZE - 1);
            RecordingExchange ex = get(file(source), headers);
            assertEquals(ResponseState.ABORTED, state());
            assertEquals("the adapter closes the connection of an aborted exchange", 1, ex.aborts.get());
            assertEquals(0, ex.finishes.get());
            assertEquals(1, Collections.frequency(source.events(), "stream.close"));
            assertEquals(1, Collections.frequency(source.events(), "source.close"));
        }
    }

    @Test
    public void REL_STATIC_001_AC10_surplusBytesAreNotSent() { // REL-STATIC-001 AC-10
        ClosingSource source = new ClosingSource(SIZE, SIZE + 9000);
        RecordingExchange ex = get(file(source));
        assertEquals(Collections.singletonList("20000"), ex.committed("Content-Length"));
        assertArrayEquals(content(0, SIZE), ex.body.toByteArray());
        assertEquals(ResponseState.COMPLETED, state());
        assertEquals(1, ex.finishes.get());
        assertEquals(READ_AND_CLOSED, source.events());

        RecordingExchange part = get(file(new ClosingSource(SIZE, SIZE + 9000)), "Range", "bytes=19990-");
        assertArrayEquals(content(19990, SIZE), part.body.toByteArray());
        assertEquals(ResponseState.COMPLETED, state());
    }
}
