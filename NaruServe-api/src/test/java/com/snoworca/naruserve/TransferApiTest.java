package com.snoworca.naruserve;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.internal.FakeTransferTime;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/** The argument, repeat and state rules of throttle and onProgress on both sides of an exchange. */
public class TransferApiTest {

    private static final long MAX_RATE = 1099511627776L;

    private final InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
    private final TestApp t = TestApp.create(adapter);

    /** What a test does with the exchange; a failure reaches the test through {@link #run}. */
    private interface Body {
        void on(Request req, Response res) throws Exception;
    }

    private interface Call {
        void run() throws Exception;
    }

    /** Runs {@code body} in a handler of a form request with an 8 byte body. */
    private ClientResponse run(Body body) throws Exception {
        List<Throwable> failures = new ArrayList<>();
        t.app().post("/x", (req, res) -> {
            try {
                body.on(req, res);
            } catch (Throwable e) {
                failures.add(e);
                throw e;
            }
        });
        t.start();
        ClientResponse answer = adapter.send(ClientRequest.of("POST", "/x").header("Content-Length", "8")
                .header("Content-Type", "application/x-www-form-urlencoded").body(new byte[8]));
        for (Throwable e : failures) {
            throw new AssertionError(e);
        }
        return answer;
    }

    private static void refused(Class<? extends Exception> type, Call call) {
        try {
            call.run();
        } catch (Exception e) {
            assertEquals(type, e.getClass());
            return;
        }
        fail("no " + type.getSimpleName());
    }

    @Test
    public void IR_HTTP_018_AC2_AC4_ratesInRangeChainAndOthersAreRefused() throws Exception { // IR-HTTP-018 AC-2; IR-HTTP-018 AC-4
        run((req, res) -> {
            for (long rate : new long[] {1, MAX_RATE}) {
                assertSame(res, res.throttle(rate));
                assertSame(req, req.throttle(rate));
            }
            assertSame(res, res.onProgress((transferred, total) -> { }));
            assertSame(req, req.onProgress((transferred, total) -> { }));
            for (long rate : new long[] {0, -1, MAX_RATE + 1, Long.MIN_VALUE, Long.MAX_VALUE}) {
                refused(IllegalArgumentException.class, () -> res.throttle(rate));
                refused(IllegalArgumentException.class, () -> req.throttle(rate));
            }
            res.send("ok");
        });
    }

    @Test
    public void IR_HTTP_018_AC5_aNullListenerIsRefused() throws Exception { // IR-HTTP-018 AC-5
        run((req, res) -> {
            refused(NullPointerException.class, () -> res.onProgress(null));
            refused(NullPointerException.class, () -> req.onProgress(null));
            res.send("ok");
        });
    }

    /** 8 bytes at 10 per second wait 0.7 s, for one byte of 10 may pass at once; the other rates differ. */
    @Test
    public void IR_HTTP_018_AC6_onlyTheLastRateAndListenerOfARequestCount() throws Exception { // IR-HTTP-018 AC-6
        FakeTransferTime time = new FakeTransferTime();
        List<String> calls = new ArrayList<>();
        run((req, res) -> {
            time.installOn(req, res);
            req.throttle(1).onProgress((transferred, total) -> calls.add("first"));
            req.onProgress((transferred, total) -> calls.add(transferred + "/" + total)).throttle(10);
            InputStream in = req.bodyStream();
            while (in.read(new byte[8]) >= 0) {
                // read to the end
            }
            res.send("ok");
        });
        assertEquals(700000000L, time.waited());
        assertTrue(calls.toString(), !calls.contains("first"));
        assertEquals("8/8", calls.get(calls.size() - 1));
    }

    @Test
    public void IR_HTTP_018_AC7_aCommittedResponseRefusesBoth() throws Exception { // IR-HTTP-018 AC-7
        List<Body> commits = Arrays.asList(
                (req, res) -> res.send("ok"),
                (req, res) -> res.stream(new ByteArrayInputStream(new byte[3]), "text/plain"),
                (req, res) -> res.sse().close(),
                (req, res) -> res.abort(null));
        for (Body commit : commits) {
            new TransferApiTest().run((req, res) -> {
                res.throttle(5).onProgress((transferred, total) -> { });
                commit.on(req, res);
                refused(IllegalStateException.class, () -> res.throttle(5));
                refused(IllegalStateException.class, () -> res.onProgress((transferred, total) -> { }));
            });
        }
    }

    @Test
    public void IR_HTTP_018_AC8_aCalledBodyStreamRefusesBothAlsoWhenTheCallFailed() throws Exception { // IR-HTTP-018 AC-8
        List<Body> takes = Arrays.asList(
                (req, res) -> req.bodyStream(),
                (req, res) -> req.bodyStream(100),
                (req, res) -> refused(HttpException.class, () -> req.bodyStream(7)),
                (req, res) -> refused(IllegalArgumentException.class, () -> req.bodyStream(0)),
                (req, res) -> {
                    req.form("a");
                    refused(BodyAlreadyConsumedException.class, () -> req.bodyStream());
                });
        for (Body take : takes) {
            ClientResponse answer = new TransferApiTest().run((req, res) -> {
                req.throttle(5).onProgress((transferred, total) -> { });
                take.on(req, res);
                refused(IllegalStateException.class, () -> req.throttle(5));
                refused(IllegalStateException.class, () -> req.onProgress((transferred, total) -> { }));
                res.throttle(5); // the response side keeps its own state
                res.send("");
            });
            assertEquals(200, answer.status());
        }
    }
}
