package com.snoworca.naruserve;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.internal.DefaultResponse;
import com.snoworca.naruserve.internal.DefaultRestApp;
import com.snoworca.naruserve.internal.FakeTransferTime;
import com.snoworca.naruserve.internal.ResponseState;
import com.snoworca.naruserve.testing.ClosingSource;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.InMemoryWebSocketChannel;
import com.snoworca.naruserve.testing.RecordingExchange;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import com.snoworca.naruserve.testing.TestApp;
import com.snoworca.naruserve.testing.TransferRoutes;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Which transfers throttle and onProgress cover, and what they leave as it is. */
public class TransferCoverageTest {

    private static final String TYPE = "application/octet-stream";
    private static final int SIZE = 20000;
    private static final long TIB = 1099511627776L;
    private static final long FIVE_GIB = 5L << 30;

    @Rule
    public final TemporaryFolder dir = new TemporaryFolder();

    private final RecordingLogger log = new RecordingLogger();
    private final InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
    private final FakeTransferTime time = new FakeTransferTime();
    private final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    private final AtomicReference<Response> response = new AtomicReference<>();
    private final AtomicReference<Throwable> thrown = new AtomicReference<>();

    private interface Body {
        void on(Request req, Response res) throws Exception;
    }

    private ProgressListener listener() {
        return (transferred, total) -> calls.add(transferred + "/" + total);
    }

    /** {@code body} as the handler of {@code ex} on this thread, with {@link #time} in place of the real one. */
    private RecordingExchange handle(RecordingExchange ex, Body body) {
        DefaultRestApp app = (DefaultRestApp) RestApp.builder().httpAdapter(new InMemoryHttpAdapter())
                .jsonCodec(new StubJsonCodec()).logger(log).build();
        app.use("/s", (req, res, next) -> {
            response.set(res);
            time.installOn(req, res);
            try {
                body.on(req, res);
            } catch (Throwable e) {
                thrown.set(e);
                throw e;
            }
        });
        app.freeze();
        app.dispatcher().handle(ex);
        return ex;
    }

    private RecordingExchange get(Body body) {
        return handle(new RecordingExchange("GET", "/s"), body);
    }

    private static RecordingExchange post(InputStream body, String... headers) {
        RecordingExchange ex = new RecordingExchange("POST", "/s", headers);
        ex.requestBody = body;
        return ex;
    }

    // FR-HTTP-040 AC-1, FR-HTTP-040 AC-2, FR-HTTP-040 AC-7, FR-HTTP-040 AC-9: every kind of body, inside the handler and
    // on another thread after it returned, with HEAD, 204 and 304
    @Test(timeout = 60000)
    public void FR_HTTP_040_AC1_AC2_AC7_AC9_everyResponseBodyIsLimitedReportedAndOtherwiseTheSame() throws Exception {
        TransferRoutes routes = new TransferRoutes(dir.getRoot());
        RestApp app = RestApp.builder().httpAdapter(adapter).jsonCodec(new StubJsonCodec()).logger(log).build();
        routes.define(app);
        app.listen(0);
        try {
            routes.exercise(TransferRoutes.inMemory(adapter));
            routes.verify();
        } finally {
            app.shutdown(5, TimeUnit.SECONDS);
        }
        List<String> lines = new ArrayList<>();
        for (String line : log.info()) {
            if (line.contains("/now/") || line.contains("/late/")) {
                lines.add(line.replaceAll("\\d+ms", "ms").replaceAll("rid=\\S+", "rid"));
            }
        }
        assertTrue(lines.toString(), lines.size() > 100);
        for (int i = 0; i < lines.size(); i += 2) {
            assertEquals("the access line of a paced answer", lines.get(i), lines.get(i + 1));
        }
        assertEquals(log.lines.toString(), 0, log.count("ERROR"));
    }

    @Test(timeout = 60000)
    public void FR_HTTP_040_AC4_bothBodyStreamsAreLimitedAndReported() throws Exception { // FR-HTTP-040 AC-4
        TransferRoutes routes = new TransferRoutes(dir.getRoot());
        TestApp t = TestApp.create(adapter);
        routes.define(t.app());
        t.start();
        routes.exerciseUploads(TransferRoutes.inMemory(adapter));

        byte[] sent = new byte[SIZE];
        handle(post(new ByteArrayInputStream(sent), "Content-Length", "" + SIZE), (req, res) -> {
            req.throttle(50000).onProgress(listener());
            InputStream in = req.bodyStream(SIZE);
            assertEquals(5000, in.read(new byte[SIZE]));
            assertEquals(0, time.waited());
            assertEquals(1, in.read(new byte[1]));
            assertEquals(20000L, time.waited());
            assertEquals("a skip counts as well", 2500, in.skip(SIZE));
            assertEquals(2500, in.skip(2499) + (in.read() >= 0 ? 1 : 0));
            assertEquals(2500, in.read(new byte[8192]));
            for (int left = 7499; left > 0; ) {
                left -= in.read(new byte[left]);
            }
            assertEquals(Arrays.asList("15001/20000", "20000/20000"), calls);
            assertEquals(300000000L, time.waited());
            assertEquals(-1, in.read());
            assertEquals(-1, in.read(new byte[1]));
            assertEquals(0, in.skip(1));
            res.send("ok");
        });
        assertEquals(null, thrown.get());
        assertEquals("nothing after the end", 2, calls.size());
        assertEquals(300000000L, time.waited());
    }

    /** A read of no bytes is not the end of a body, also when its length is unknown. */
    @Test
    public void FR_HTTP_040_AC4_anEmptyReadEndsNothing() throws Exception { // FR-HTTP-040 AC-4
        handle(post(new ByteArrayInputStream(new byte[SIZE]), "Transfer-Encoding", "chunked"), (req, res) -> {
            req.throttle(50000).onProgress(listener());
            InputStream in = req.bodyStream(SIZE);
            assertEquals(0, in.read(new byte[0]));
            assertEquals(0, in.read(new byte[5], 2, 0));
            assertEquals(0, in.skip(0));
            assertEquals(Collections.emptyList(), calls);
            while (in.read(new byte[8192]) >= 0) {
                assertTrue(calls.toString(), !calls.contains(SIZE + "/-1"));
            }
            res.send("ok");
        });
        assertEquals(null, thrown.get());
        // 0.3 s for the bytes, and 0.05 s of the read that finds the end: it could have brought another 2500
        assertEquals(350000000L, time.waited(), 100);
        assertEquals(SIZE + "/-1", calls.get(calls.size() - 1));
    }

    @Test
    public void FR_HTTP_040_AC4_theOtherBodyReadersAreNeitherLimitedNorReported() throws Exception { // FR-HTTP-040 AC-4
        String part = "--b\r\nContent-Disposition: form-data; name=\"f\"; filename=\"a\"\r\n\r\ndata\r\n--b--\r\n";
        String multipart = "multipart/form-data; boundary=b";
        Object[][] readers = {
            {"application/json", "\"x\"", (Body) (req, res) -> res.send(req.body(String.class))},
            {"application/x-www-form-urlencoded", "f=x", (Body) (req, res) -> res.send(req.form("f"))},
            {multipart, part, (Body) (req, res) -> res.send("" + req.parts().size())},
            {multipart, part, (Body) (req, res) -> res.send(req.file("f").filename())}};
        for (Object[] r : readers) {
            byte[] sent = ((String) r[1]).getBytes("US-ASCII");
            RestApp app = RestApp.builder().httpAdapter(new InMemoryHttpAdapter()).logger(log)
                    .jsonCodec(new com.snoworca.naruserve.spi.JsonCodec() {
                        @Override
                        @SuppressWarnings("unchecked")
                        public <T> T decode(java.io.Reader reader, java.lang.reflect.Type type) throws IOException {
                            while (reader.read() >= 0) {
                                // read to the end
                            }
                            return (T) "x";
                        }

                        @Override
                        public void encode(Object value, java.io.Writer writer) {
                            throw new UnsupportedOperationException();
                        }
                    }).build();
            app.post("/s", (req, res) -> {
                time.installOn(req, res);
                req.throttle(1).onProgress(listener());
                ((Body) r[2]).on(req, res);
            });
            ((DefaultRestApp) app).freeze();
            RecordingExchange ex = post(new ByteArrayInputStream(sent), "Content-Type", (String) r[0],
                    "Content-Length", "" + sent.length);
            ((DefaultRestApp) app).dispatcher().handle(ex);
            assertEquals(r[0] + " " + ex.body, 200, ex.status);
        }
        assertFalse(time.used());
        assertEquals(Collections.emptyList(), calls);
    }

    @Test(timeout = 30000)
    public void FR_HTTP_040_AC3_eventStreamsAndWebSocketsAreLeftAlone() throws Exception { // FR-HTTP-040 AC-3
        TestApp t = TestApp.create(adapter);
        t.app().use((req, res, next) -> {
            time.installOn(req, res);
            req.throttle(1).onProgress(listener());
            res.throttle(1).onProgress(listener());
            next.run();
        });
        t.app().get("/events", (req, res) -> {
            SseClient events = res.sse();
            events.send("one");
            events.send("e", "two");
            events.send("three");
            events.close();
        });
        t.app().ws("/ws", (req, ws) -> ws.onText(ws::sendText));
        assertEquals("data: one\n\nevent: e\ndata: two\n\ndata: three\n\n", t.send("GET", "/events").text());
        Future<ClientResponse> session = adapter.submit(ClientRequest.upgrade("/ws"));
        InMemoryWebSocketChannel channel = adapter.nextChannel(10, TimeUnit.SECONDS);
        channel.clientText("hello websocket");
        channel.clientClose(1000, "bye");
        assertEquals(101, session.get(10, TimeUnit.SECONDS).status());
        assertFalse(time.used());
        assertEquals(Collections.emptyList(), calls);
        t.app().shutdown(5, TimeUnit.SECONDS);
    }

    @Test(timeout = 30000)
    public void FR_HTTP_040_AC6_concurrentRequestsKeepTheirOwnSettings() throws Exception { // FR-HTTP-040 AC-6
        TestApp t = TestApp.create(adapter);
        CyclicBarrier bothWaiting = new CyclicBarrier(2);
        FakeTransferTime[] times = {new FakeTransferTime(), new FakeTransferTime(), new FakeTransferTime()};
        List<List<String>> heard = Arrays.asList(new ArrayList<>(), new ArrayList<>());
        long[] rates = {20000, 100000};
        for (int i = 0; i < 2; i++) {
            AtomicInteger waits = new AtomicInteger();
            times[i].onWait = () -> {
                if (waits.getAndIncrement() == 0) {
                    try {
                        bothWaiting.await(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
            };
        }
        t.app().get("/:i", (req, res) -> {
            int i = Integer.parseInt(req.param("i"));
            times[i].installOn(req, res);
            if (i < 2) {
                res.throttle(rates[i]).onProgress((transferred, total) -> heard.get(i).add(i + ":" + transferred));
            }
            res.send(new byte[SIZE]);
        });
        t.start();
        Future<ClientResponse> slow = adapter.submit(ClientRequest.of("GET", "/0"));
        Future<ClientResponse> fast = adapter.submit(ClientRequest.of("GET", "/1"));
        assertEquals(SIZE, slow.get(20, TimeUnit.SECONDS).body().length);
        assertEquals(SIZE, fast.get(20, TimeUnit.SECONDS).body().length);
        assertEquals(SIZE, t.send("GET", "/2").body().length);
        t.app().shutdown(5, TimeUnit.SECONDS);
        assertEquals(900000000L, times[0].waited(), 100);
        assertEquals(100000000L, times[1].waited(), 100);
        assertFalse(times[2].used());
        assertEquals("0:" + SIZE, heard.get(0).get(heard.get(0).size() - 1));
        assertEquals(Collections.singletonList("1:" + SIZE), heard.get(1));
    }

    /** The settings are fixed from the start of the commit, not from its end. */
    @Test
    public void IR_HTTP_018_AC7_aRunningCommitRefusesBoth() { // IR-HTTP-018 AC-7
        RecordingExchange ex = new RecordingExchange("GET", "/s");
        AtomicInteger refused = new AtomicInteger();
        ex.onCommit = () -> {
            for (Runnable set : Arrays.<Runnable>asList(() -> response.get().throttle(5),
                    () -> response.get().onProgress(listener()))) {
                try {
                    set.run();
                } catch (IllegalStateException e) {
                    refused.incrementAndGet();
                }
            }
        };
        handle(ex, (req, res) -> res.send("ok"));
        assertEquals(200, ex.status);
        assertEquals(2, refused.get());
        assertEquals(Collections.emptyList(), calls);
    }

    /** Only the last of repeated settings counts on the response side too. */
    @Test
    public void IR_HTTP_018_AC6_onlyTheLastRateAndListenerOfAResponseCount() { // IR-HTTP-018 AC-6
        get((req, res) -> res.throttle(1).onProgress((transferred, total) -> calls.add("first"))
                .onProgress(listener()).throttle(10).send("12345678"));
        assertEquals(700000000L, time.waited());
        assertEquals(Arrays.asList("3/8", "5/8", "7/8", "8/8"), calls);
    }

    @Test
    public void FR_HTTP_040_AC1_eachSettingWorksAlone() { // FR-HTTP-040 AC-1
        for (Body send : Arrays.<Body>asList((req, res) -> res.send(new byte[SIZE]),
                (req, res) -> res.stream(new ByteArrayInputStream(new byte[SIZE]), TYPE))) {
            long before = time.waited();
            assertEquals(SIZE, get((req, res) -> {
                res.throttle(50000);
                send.on(req, res);
            }).body.size());
            assertEquals(300000000L, time.waited() - before, 100);
            assertEquals(Collections.emptyList(), calls);
            assertEquals(SIZE, get((req, res) -> {
                res.onProgress(listener());
                send.on(req, res);
            }).body.size());
            assertEquals(300000000L, time.waited() - before, 100);
            assertEquals(1, calls.size());
            assertTrue(calls.toString(), calls.get(0).startsWith(SIZE + "/"));
            calls.clear();
        }
    }

    @Test
    public void FR_HTTP_040_AC1_anErrorAnswerAndAnEmptyBodyAreBodiesToo() { // FR-HTTP-040 AC-1
        RecordingExchange error = get((req, res) -> {
            res.throttle(100000).onProgress(listener());
            throw new HttpException(409, "conflict");
        });
        assertEquals(409, error.status);
        assertEquals(Collections.singletonList(error.body.size() + "/" + error.body.size()), calls);
        calls.clear();
        assertEquals(200, get((req, res) -> res.onProgress(listener()).end()).status);
        assertEquals(Collections.singletonList("0/0"), calls);
    }

    /** Settings do not delay a sent body to the end of the handler: what fails after it changes nothing. */
    @Test
    public void FR_HTTP_040_AC7_aHandlerThatFailsAfterSendChangesNothing() { // FR-HTTP-040 AC-7
        for (Body settings : settings()) {
            thrown.set(null);
            RecordingExchange ex = new RecordingExchange("GET", "/s");
            handle(ex, (req, res) -> {
                settings.on(req, res);
                res.send(new byte[SIZE]);
                assertEquals("sent before the handler returns", SIZE, ex.body.size());
                throw new IllegalStateException("after send");
            });
            assertEquals("after send", thrown.get().getMessage());
            assertEquals(200, ex.status);
            assertEquals(SIZE, ex.body.size());
            assertEquals(1, ex.finishes.get());
            assertEquals(0, ex.aborts.get());
        }
    }

    /** Each setting alone, both and none leave a longer source at the committed length. */
    @Test
    public void FR_HTTP_040_AC7_noByteBeyondTheLength() { // FR-HTTP-040 AC-7; FR-HTTP-040 AC-9
        for (Body settings : settings()) {
            RecordingExchange relayed = get((req, res) -> {
                settings.on(req, res);
                res.relay(new ByteArrayInputStream(new byte[SIZE]), 1000);
            });
            assertEquals(1000, relayed.body.size());
            ClosingSource source = new ClosingSource(SIZE);
            RecordingExchange range = handle(new RecordingExchange("GET", "/s", "Range", "bytes=100-1099"), (req, res) -> {
                settings.on(req, res);
                res.file(source, TYPE);
            });
            assertEquals(206, range.status);
            assertEquals(1000, range.body.size());
        }
        assertEquals(Arrays.asList("1000/1000", "1000/1000", "1000/1000", "1000/1000"), calls);
    }

    private List<Body> settings() {
        return Arrays.asList((req, res) -> { }, (req, res) -> res.throttle(50000), (req, res) -> res.onProgress(listener()),
                (req, res) -> res.throttle(50000).onProgress(listener()));
    }

    /** Runs a transfer that breaks at one step; the stream and the source are closed once and nothing is final. */
    @Test
    public void FR_HTTP_040_AC7_aBrokenOrAbortedTransferClosesItsSourceOnce() { // FR-HTTP-040 AC-7
        Throwable[] failures = {new IOException("x"), new IllegalStateException("x"), new AssertionError("x")};
        for (Throwable failure : failures) {
            for (boolean late : new boolean[] {false, true}) {
                ClosingSource source = new ClosingSource(SIZE);
                source.readFailure = failure;
                source.failAt = 10000;
                RecordingExchange ex = send(source, late);
                assertEquals(10000, ex.body.size());
                assertBroken(source, ex);
            }
        }
        for (boolean late : new boolean[] {false, true}) {
            ClosingSource source = new ClosingSource(SIZE);
            time.onWait = () -> response.get().abort(null);
            RecordingExchange ex = send(source, late);
            time.onWait = () -> { };
            assertEquals("no write after an abort during the wait", 5000, ex.body.size());
            assertBroken(source, ex);

            time.onWait = () -> response.get().abort(null);
            RecordingExchange bytes = new RecordingExchange("GET", "/s");
            run(bytes, late, res -> res.throttle(50000).onProgress(listener()).send(new byte[SIZE]));
            time.onWait = () -> { };
            assertEquals(5000, bytes.body.size());
            assertEquals(0, bytes.finishes.get());
            assertEquals(1, bytes.aborts.get());
        }
        for (Runnable end : new Runnable[] {() -> response.get().abort(null), () -> {
            throw new IllegalStateException("finish");
        }}) {
            ClosingSource source = new ClosingSource(100);
            RecordingExchange ex = new RecordingExchange("GET", "/s");
            ex.onFinish = end;
            handle(ex, (req, res) -> res.onProgress(listener()).file(source, TYPE));
            assertEquals(100, ex.body.size());
            assertEquals(ResponseState.ABORTED, ((DefaultResponse) response.get()).state());
            assertEquals(Arrays.asList("open(0)", "read", "stream.close", "source.close"), source.events());
        }
        assertEquals("no call at the end", Collections.emptyList(), calls);
    }

    /** What a response sends, inside the handler or, when {@code late}, after it returned. */
    private interface Sending {
        void on(Response res);
    }

    private void run(RecordingExchange ex, boolean late, Sending sending) {
        if (late) {
            handle(ex, (req, res) -> { });
        }
        Runnable task = () -> {
            try {
                if (late) {
                    sending.on(response.get());
                } else {
                    handle(ex, (req, res) -> sending.on(res));
                }
            } catch (AssertionError expected) {
                // an Error of the source passes the core
            }
        };
        Thread thread = new Thread(task, "transfer-coverage");
        thread.start();
        try {
            thread.join(10000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private RecordingExchange send(ClosingSource source, boolean late) {
        RecordingExchange ex = new RecordingExchange("GET", "/s");
        run(ex, late, res -> res.throttle(50000).onProgress(listener()).file(source, TYPE));
        return ex;
    }

    private void assertBroken(ClosingSource source, RecordingExchange ex) {
        assertEquals(Arrays.asList("open(0)", "read", "stream.close", "source.close"), source.events());
        assertEquals(ResponseState.ABORTED, ((DefaultResponse) response.get()).state());
        assertEquals(1, ex.aborts.get());
        assertEquals(0, ex.finishes.get());
    }

    @Test
    public void FR_HTTP_040_AC7_aFailingListenerChangesNothing() { // FR-HTTP-040 AC-7
        for (Throwable failure : new Throwable[] {new IOException("x"), new IllegalStateException("x"),
            new AssertionError("x")}) {
            ClosingSource source = new ClosingSource(SIZE);
            RecordingExchange ex = get((req, res) -> res.throttle(50000).onProgress((transferred, total) -> {
                calls.add("" + transferred);
                TransferCoverageTest.<RuntimeException>raise(failure);
            }).file(source, TYPE));
            assertArrayEquals(ContentSourceApiTest.content(0, SIZE), ex.body.toByteArray());
            assertEquals(1, ex.finishes.get());
            assertEquals(Arrays.asList("open(0)", "read", "stream.close", "source.close"), source.events());
            assertEquals(Arrays.asList("15000", "20000"), calls);
            assertEquals(Collections.singletonList(failure), log.errors);
            calls.clear();
            log.errors.clear();
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void raise(Throwable failure) throws T {
        throw (T) failure;
    }

    @Test
    public void FR_HTTP_040_AC7_thePacedBodyStreamKeepsItsRules() { // FR-HTTP-040 AC-7
        AtomicInteger closes = new AtomicInteger();
        InputStream sent = new ByteArrayInputStream(new byte[SIZE]) {
            @Override
            public void close() {
                closes.incrementAndGet();
            }
        };
        handle(post(sent, "Content-Length", "" + SIZE), (req, res) -> {
            req.throttle(50000).onProgress(listener());
            InputStream in = req.bodyStream();
            assertSame(in, req.bodyStream());
            assertEquals(0, in.read(new byte[0]));
            assertEquals(0, in.skip(0));
            assertSame("nothing was taken", in, req.bodyStream());
            assertThrows(IllegalStateException.class, () -> req.bodyStream(5));
            assertThrows(IndexOutOfBoundsException.class, () -> in.read(new byte[1], 0, -1));
            assertFalse(in.markSupported());
            assertEquals(0, in.read());
            assertThrows(BodyAlreadyConsumedException.class, req::bodyStream);
            in.close();
            assertThrows(IOException.class, in::read);
            assertThrows(IOException.class, () -> in.skip(1));
            res.send("ok");
        });
        assertEquals(null, thrown.get());
        assertEquals(1, closes.get());
        assertEquals("no call for a body closed early", Collections.emptyList(), calls);
    }

    @Test
    public void FR_HTTP_040_AC7_aBodyStreamClosedDuringAWaitTakesNothingMore() { // FR-HTTP-040 AC-7
        List<Callable<?>> takes = new ArrayList<>();
        AtomicReference<InputStream> stream = new AtomicReference<>();
        takes.add(() -> stream.get().read());
        takes.add(() -> stream.get().read(new byte[10]));
        takes.add(() -> stream.get().skip(10));
        for (Callable<?> take : takes) {
            Asked source = new Asked(SIZE, true);
            handle(post(source, "Content-Length", "" + SIZE), (req, res) -> {
                req.throttle(10).onProgress(listener());
                stream.set(req.bodyStream());
                assertEquals(0, stream.get().read());
                time.onWait = () -> close(stream.get());
                assertThrows(IOException.class, take);
                time.onWait = () -> { };
                res.send("ok");
            });
            assertEquals(null, thrown.getAndSet(null));
            assertEquals(Collections.singletonList(1), source.reads);
            assertEquals(SIZE - 1, source.left);
        }
        assertEquals(Collections.emptyList(), calls);
    }

    @Test(timeout = 30000)
    public void FR_HTTP_040_AC4_anEmptyUploadEndsAtOnceWithOneCall() { // FR-HTTP-040 AC-4
        handle(post(new Asked(0, false), "Content-Length", "0"), (req, res) -> {
            req.throttle(10).onProgress(listener());
            InputStream in = req.bodyStream();
            assertEquals(-1, in.read(new byte[10]));
            assertEquals(-1, in.read());
            res.send("ok");
        });
        assertEquals(null, thrown.get());
        assertEquals(0, time.waited());
        assertEquals(Collections.singletonList("0/0"), calls);
    }

    @Test
    public void FR_HTTP_040_AC1_AC4_theLastCallComesOnceWhenAnIntervalEndsWithIt() { // FR-HTTP-040 AC-1, FR-HTTP-040 AC-4
        List<String> once = Collections.singletonList("15000/15000");
        get((req, res) -> res.throttle(50000).onProgress(listener()).send(new byte[15000]));
        assertEquals(once, calls);
        calls.clear();
        handle(post(new Asked(15000, false), "Content-Length", "15000"), (req, res) -> {
            req.throttle(50000).onProgress(listener());
            InputStream in = req.bodyStream();
            while (in.read(new byte[8192]) >= 0) {
                // read to the end
            }
            res.send("ok");
        });
        assertEquals(once, calls);
    }

    @Test
    public void FR_HTTP_040_AC7_anUploadThatMissesBytesHasNoLastCall() { // FR-HTTP-040 AC-7
        handle(post(new Asked(50, false), "Content-Length", "100"), (req, res) -> {
            req.onProgress(listener());
            InputStream in = req.bodyStream();
            assertEquals(50, in.read(new byte[100]));
            try {
                assertEquals(-1, in.read());
            } catch (IOException e) {
                // a reader that reports the missing bytes is as good
            }
            res.send("ok");
        });
        assertEquals(null, thrown.get());
        assertEquals(Collections.emptyList(), calls);
    }

    private static void close(InputStream in) {
        try {
            in.close();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void FR_HTTP_040_AC7_aFailingUploadListenerIsLoggedOnceByTheApp() { // FR-HTTP-040 AC-7
        IOException failure = new IOException("listener");
        RecordingExchange ex = handle(post(new Asked(SIZE, false), "Content-Length", "" + SIZE), (req, res) -> {
            req.throttle(50000).onProgress((transferred, total) -> {
                calls.add("" + transferred);
                throw failure;
            });
            InputStream in = req.bodyStream();
            long taken = 0;
            for (int n; (n = in.read(new byte[8192])) >= 0; ) {
                taken += n;
            }
            res.send("" + taken);
        });
        assertEquals("" + SIZE, ex.body.toString());
        assertEquals(Arrays.asList("15000", "20000"), calls);
        assertEquals(Collections.singletonList(failure), log.errors);
    }

    private static void assertThrows(Class<? extends Exception> type, Callable<?> call) {
        try {
            call.call();
        } catch (Exception e) {
            assertTrue(e.toString(), type.isInstance(e));
            return;
        }
        fail("no " + type.getSimpleName());
    }

    /** A stream of {@code left} bytes that notes the length of every read asked of it and does not fill the buffer. */
    private static final class Asked extends InputStream {
        final List<Integer> reads = new ArrayList<>();
        final boolean note;
        long left;

        Asked(long left, boolean note) {
            this.left = left;
            this.note = note;
        }

        @Override
        public int read() {
            return read(new byte[1], 0, 1) < 0 ? -1 : 0;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (note) {
                reads.add(len);
            }
            if (left == 0) {
                return -1;
            }
            int n = (int) Math.min(len, left);
            left -= n;
            return n;
        }

        @Override
        public long skip(long n) {
            long k = Math.min(n, left);
            left -= k;
            return k;
        }
    }

    // The sizes are those of 0.12.0: FR-HTTP-014 AC-4 fixed the 8192 bytes, and send always wrote once
    @Test
    public void FR_HTTP_040_AC8_withoutASettingTheReadsAndWritesAreThoseOf0120() throws Exception { // FR-HTTP-040 AC-8
        Asked streamed = new Asked(SIZE, true);
        Asked relayed = new Asked(SIZE, true);
        assertEquals(Arrays.asList(8192, 8192, 3616), writes((req, res) -> res.stream(streamed, TYPE)));
        assertEquals(Arrays.asList(8192, 8192, 8192, 8192), streamed.reads);
        assertEquals(Arrays.asList(8192, 8192, 3616), writes((req, res) -> res.relay(relayed, SIZE)));
        assertEquals(Arrays.asList(8192, 8192, 3616), relayed.reads);
        assertEquals(Collections.singletonList(SIZE), writes((req, res) -> res.send(new byte[SIZE])));
        assertEquals(Collections.singletonList(1), writes((req, res) -> res.json(1)));
        assertEquals(Collections.singletonList(SIZE), writes((req, res) -> res.html(new String(new char[SIZE]))));
        assertEquals(Collections.emptyList(), writes((req, res) -> res.end()));

        Asked upload = new Asked(SIZE, true);
        handle(post(upload, "Content-Length", "" + SIZE), (req, res) -> {
            InputStream in = req.bodyStream();
            assertEquals(12345, in.read(new byte[12345]));
            assertEquals(7655, in.read(new byte[SIZE]));
            assertNoSettings(req, res, in);
            res.send("ok");
        });
        assertEquals(null, thrown.get());
        assertEquals(Arrays.asList(12345, 7655), upload.reads);
        assertFalse("a clock was read", time.used());
    }

    /** Only settings make the objects of a paced or reported transfer, and only throttle and onProgress make settings. */
    @Test
    public void FR_HTTP_040_AC8_onlySettingsCreateTransferObjects() throws Exception { // FR-HTTP-040 AC-8
        List<String> created = new ArrayList<>();
        Pattern creation = Pattern.compile("new (Transfer\\w+)\\(|(TransferSettings\\.with\\w+)\\(");
        File[] sources = new File(System.getProperty("user.dir"), "src/main/java/com/snoworca/naruserve/internal").listFiles();
        Arrays.sort(sources);
        for (File source : sources) {
            Matcher m = creation.matcher(source.isFile()
                    ? new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8) : "");
            while (m.find()) {
                String what = m.group(1) != null ? m.group(1) : m.group(2);
                if (!what.equals("TransferTime")) { // the one shared system clock
                    created.add(source.getName().replace(".java", "") + ": " + what);
                }
            }
        }
        assertEquals(Arrays.asList(
                "DefaultRequest: TransferSettings.withRate", "DefaultRequest: TransferSettings.withListener",
                "DefaultResponse: TransferSettings.withRate", "DefaultResponse: TransferSettings.withListener",
                "TransferSettings: TransferSettings", "TransferSettings: TransferSettings",
                "TransferSettings: TransferMeter", "TransferSettings: TransferThrottle",
                "TransferSettings: TransferProgress"), created);
    }

    private static void assertNoSettings(Request req, Response res, InputStream in) throws Exception {
        for (Object[] f : new Object[][] {{req, "transfer"}, {res, "transfer"}, {in, "meter"}}) {
            java.lang.reflect.Field field = f[0].getClass().getDeclaredField((String) f[1]);
            field.setAccessible(true);
            assertEquals(null, field.get(f[0]));
        }
    }

    /** The lengths of the body writes that {@code body} makes. */
    private List<Integer> writes(Body body) {
        RecordingExchange ex = new RecordingExchange("GET", "/s");
        List<Integer> sizes = new ArrayList<>();
        AtomicInteger seen = new AtomicInteger();
        ex.onWrite = () -> {
            if (ex.bodyBytes.get() > seen.get()) {
                sizes.add((int) ex.bodyBytes.get() - seen.get());
                seen.set((int) ex.bodyBytes.get());
            }
        };
        handle(ex, body);
        ex.onWrite.run();
        return sizes;
    }

    @Test
    public void FR_HTTP_040_AC10_theLimitOfBodyStreamHoldsUnderAThrottle() { // FR-HTTP-040 AC-10
        Asked declared = new Asked(SIZE, true);
        RecordingExchange refused = handle(post(declared, "Content-Length", "" + SIZE), (req, res) -> {
            req.throttle(1).onProgress(listener());
            req.bodyStream(SIZE - 1);
        });
        assertEquals(413, refused.status);
        assertEquals(413, ((HttpException) thrown.get()).status());
        assertEquals(Collections.emptyList(), declared.reads);
        assertFalse(time.used());
        thrown.set(null);

        for (boolean skip : new boolean[] {false, true}) {
            handle(post(new Asked(SIZE, false), "Transfer-Encoding", "chunked"), (req, res) -> {
                req.throttle(50000).onProgress(listener());
                InputStream in = req.bodyStream(7000);
                long taken = 0;
                try {
                    while (true) {
                        taken += skip ? in.skip(8192) : in.read(new byte[8192]);
                        assertTrue("past the limit", taken <= 7000);
                    }
                } catch (BodyTooLargeException e) {
                    assertEquals(7000, taken);
                    assertEquals(7000, e.limit());
                }
                assertThrows(BodyTooLargeException.class, in::read);
                res.send("ok");
            });
            assertEquals(null, thrown.get());
        }
        assertEquals("no final call", Collections.emptyList(), calls);
    }

    // FR-HTTP-040 AC-1, FR-HTTP-040 AC-4: lengths above 4 GiB at the largest rate, without real bytes
    @Test(timeout = 60000)
    public void FR_HTTP_040_AC1_AC4_lengthsAboveFourGibAreCountedWhole() {
        for (long total : new long[] {FIVE_GIB, -1}) {
            RecordingExchange ex = new RecordingExchange("GET", "/s");
            ex.keepBody = false;
            handle(ex, (req, res) -> res.throttle(TIB).onProgress(listener())
                    .relay(new Asked(FIVE_GIB, false), total));
            assertEquals(FIVE_GIB, ex.bodyBytes.get());
            assertEquals(FIVE_GIB + "/" + total, calls.get(calls.size() - 1));
            calls.clear();
        }
        handle(post(new Asked(FIVE_GIB, false), "Content-Length", "" + FIVE_GIB), (req, res) -> {
            req.throttle(TIB).onProgress(listener());
            InputStream in = req.bodyStream(TIB);
            assertEquals("a skip beyond int", 3L << 30, in.skip(3L << 30));
            long taken = 3L << 30;
            for (int n; (n = in.read(new byte[1 << 20])) >= 0; ) {
                taken += n;
            }
            assertEquals(FIVE_GIB, taken);
            res.send("ok");
        });
        assertEquals(null, thrown.get());
        assertEquals(FIVE_GIB + "/" + FIVE_GIB, calls.get(calls.size() - 1));
    }

    /** The one test on the real clock: 1000 bytes at 5000 per second, 500 of them at once, take 100 ms. */
    @Test(timeout = 30000)
    public void FR_HTTP_040_AC1_theSystemClockPacesAnAppByDefault() { // FR-HTTP-040 AC-1
        TestApp t = TestApp.create(adapter);
        t.app().get("/x", (req, res) -> res.throttle(5000).send(new byte[1000]));
        t.start();
        long start = System.nanoTime();
        assertEquals(1000, t.send("GET", "/x").body().length);
        long took = System.nanoTime() - start;
        assertTrue(took + " ns", took >= TimeUnit.MILLISECONDS.toNanos(95));
        t.app().shutdown(5, TimeUnit.SECONDS);
    }
}
