package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.AppState;
import com.snoworca.naruserve.Deferred;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Test;

/** What happens to a request whose handler returned and never answered. */
public class ResponseTimeoutSocketTest {

    private static final long TIMEOUT_MS = 700;

    private RecordingLogger log = new RecordingLogger();
    private final Timer later = new Timer(true);
    private RestApp app;
    private int port;

    private void start(long timeoutMillis) {
        app = RestApp.builder().httpAdapter(new TinyHttpdAdapter()).jsonCodec(new StubJsonCodec()).logger(log).build();
        app.server(o -> o.maxWorkers(2).maxSseStreams(1).responseTimeout(timeoutMillis, TimeUnit.MILLISECONDS));
        app.get("/ok", (req, res) -> res.send("ok"));
        app.get("/forgotten", (req, res) -> { });
        app.get("/late", (req, res) -> after(timeoutMillis / 2, () -> res.send("late")));
        app.getAsync("/work", (req, res, next) -> {
            Deferred work = new Deferred();
            after(timeoutMillis * 2, () -> {
                res.send("worked");
                work.resolve();
            });
            return work;
        });
        app.useAsync("/slow-check", (req, res, next) -> {
            Deferred check = new Deferred();
            after(timeoutMillis * 2, () -> {
                next.run();
                check.resolve();
            });
            return check;
        });
        app.ws("/slow-check", (req, session) -> { });
        app.ws("/session", (req, session) -> after(timeoutMillis * 2, () -> session.sendText("still open")));
        app.get("/events", (req, res) -> {
            com.snoworca.naruserve.SseClient client = res.sse();
            after(timeoutMillis * 2, () -> {
                client.send("event");
                client.close();
            });
        });
        port = app.listen(0).port();
    }

    private void after(long millis, Runnable action) {
        later.schedule(new TimerTask() {
            @Override
            public void run() {
                action.run();
            }
        }, millis);
    }

    @After
    public void stop() {
        later.cancel();
        if (app != null && app.state() == AppState.RUNNING) {
            app.shutdown(5, TimeUnit.SECONDS);
        }
    }

    private List<String> warnings() {
        List<String> found = new ArrayList<>();
        for (String line : new ArrayList<>(log.lines)) {
            if (line.contains("has no answer")) {
                found.add(line);
            }
        }
        return found;
    }

    private String get(String path) throws Exception {
        return Http.send(port, Http.get(path));
    }

    // SEC-ENGINE-012 AC-7: a slow logger or client holds up only the request it belongs to
    @Test(timeout = 30000)
    public void SEC_ENGINE_012_AC7_oneBlockedAnswerDoesNotDelayTheOthers() throws Exception {
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        log = new RecordingLogger() {
            @Override
            public void warn(String message) {
                if (message.contains("has no answer") && first.getAndSet(false)) {
                    blocked.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                super.warn(message);
            }
        };
        start(TIMEOUT_MS);
        FutureTask<String> slow = new FutureTask<>(() -> get("/forgotten"));
        new Thread(slow, "slow-client").start();
        assertTrue(blocked.await(10, TimeUnit.SECONDS));
        try {
            assertTrue(get("/forgotten").startsWith("HTTP/1.1 503"));
        } finally {
            release.countDown();
        }
        assertTrue(slow.get(10, TimeUnit.SECONDS).startsWith("HTTP/1.1 503"));
    }

    // SEC-ENGINE-012 AC-1
    @Test(timeout = 30000)
    public void SEC_ENGINE_012_AC1_forgottenRequestsOfClientsThatLeftGiveTheirWorkersBack() throws Exception {
        start(TIMEOUT_MS);
        for (int i = 0; i < 3; i++) { // every worker of the pool
            try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
                OutputStream out = s.getOutputStream();
                out.write("GET /forgotten HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                Thread.sleep(100);
                s.setSoLinger(true, 0); // the client is gone: RST
            }
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        int status = 0;
        while (status != 200 && System.nanoTime() < end) {
            Thread.sleep(200);
            try {
                status = Http.status(get("/ok"));
            } catch (java.io.IOException | RuntimeException busy) {
                status = 0;
            }
        }
        assertEquals(200, status);
        while (warnings().size() < 3 && System.nanoTime() < end) { // the first freed worker already answers /ok
            Thread.sleep(20);
        }
        assertEquals(3, warnings().size());
    }

    // SEC-ENGINE-012 AC-2
    @Test(timeout = 30000)
    public void SEC_ENGINE_012_AC2_aWaitingClientGets503AndTheLogNamesTheRequest() throws Exception {
        start(TIMEOUT_MS);
        long begin = System.nanoTime();
        String response = get("/forgotten");
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
        assertEquals(response, 503, Http.status(response));
        assertTrue("took " + tookMs, tookMs >= TIMEOUT_MS);
        assertEquals(1, warnings().size());
        String line = warnings().get(0);
        assertTrue(line, line.contains(" GET /forgotten has no answer 700 ms after its handler returned"));
    }

    // SEC-ENGINE-012 AC-3
    @Test(timeout = 30000)
    public void SEC_ENGINE_012_AC3_anOpenDeferredKeepsItsRequestAndIsReportedOnce() throws Exception {
        start(TIMEOUT_MS);
        String response = get("/work");
        assertEquals(response, 200, Http.status(response));
        assertTrue(response, response.contains("worked"));
        assertEquals(warnings().toString(), 1, warnings().size());
        assertTrue(warnings().get(0), warnings().get(0).contains("Deferred"));
    }

    // SEC-ENGINE-012 AC-4
    @Test(timeout = 30000)
    public void SEC_ENGINE_012_AC4_aLateAnswerInTimeAndAStartedStreamAreNotTouched() throws Exception {
        start(TIMEOUT_MS);
        assertTrue(get("/late").contains("late"));
        assertTrue(get("/events").contains("data: event"));
        assertEquals(warnings().toString(), 0, warnings().size());
    }

    // SEC-ENGINE-012 AC-6
    @Test(timeout = 30000)
    public void SEC_ENGINE_012_AC6_anOpenWebSocketSessionIsNoUnansweredRequest() throws Exception {
        start(TIMEOUT_MS);
        try (RawWebSocketClient client = RawWebSocketClient.open(port, "/session")) {
            assertTrue(client.handshake, client.handshake.startsWith("HTTP/1.1 101"));
            client.setReadTimeout(10000);
            assertEquals("still open", client.readFrame(RawWebSocketClient.TEXT).text());
            assertEquals(warnings().toString(), 0, warnings().size());
        }
    }

    // SEC-ENGINE-012 AC-6
    @Test(timeout = 30000)
    public void SEC_ENGINE_012_AC6_anUpgradeWhoseCheckIsStillOpenIsReportedOnceAndThenOpens() throws Exception {
        start(TIMEOUT_MS);
        try (RawWebSocketClient client = RawWebSocketClient.open(port, "/slow-check")) {
            assertTrue(client.handshake, client.handshake.startsWith("HTTP/1.1 101"));
        }
        assertEquals(warnings().toString(), 1, warnings().size());
        assertTrue(warnings().get(0), warnings().get(0).contains("Deferred"));
    }
}
