package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.SseClient;
import com.snoworca.naruserve.testing.NoLeftoverThreads;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.TestCertificates;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import com.snoworca.naruserve.tinyhttpd.TlsAdapterTest.Tls;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.net.ssl.SSLSocket;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

/** HTTPS, WSS and SSE over real TLS sockets of an app on {@code TinyHttpdAdapter(TlsConfig)} (FR-ENGINE-016). */
public class TlsSocketTest {

    // I-015: no naruserve-* thread outlives the test
    @Rule
    public final NoLeftoverThreads noLeftoverThreads = new NoLeftoverThreads();

    private RestApp app;

    @After
    public void stop() {
        if (app != null) {
            app.shutdown(2, TimeUnit.SECONDS);
        }
    }

    private RestApp tlsApp() throws Exception {
        app = RestApp.builder().httpAdapter(new TinyHttpdAdapter(Tls.config()))
                .jsonCodec(new AuthFailureFloorSocketTest.MiniCodec()).logger(new RecordingLogger()).build();
        return app;
    }

    private static void write(SSLSocket s, String raw) throws IOException {
        s.getOutputStream().write(raw.getBytes(StandardCharsets.UTF_8));
        s.getOutputStream().flush();
    }

    /** Reads until the bytes received so far, as ISO-8859-1 text, end with {@code end}. */
    private static String readUntil(InputStream in, String end) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        String text = "";
        while (!text.endsWith(end)) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("end of stream before " + end + ": " + text);
            }
            all.write(b);
            text = new String(all.toByteArray(), StandardCharsets.ISO_8859_1);
        }
        return text;
    }

    /** One response with a Content-Length body off a connection that stays open. */
    private static String readResponse(InputStream in) throws IOException {
        String head = readUntil(in, "\r\n\r\n");
        byte[] body = new byte[Integer.parseInt(Http.header(head, "Content-Length"))];
        for (int off = 0; off < body.length; ) {
            int n = in.read(body, off, body.length - off);
            if (n < 0) {
                throw new EOFException("end of stream inside the body of " + head);
            }
            off += n;
        }
        return head + new String(body, StandardCharsets.UTF_8);
    }

    // FR-ENGINE-016 AC-1: GET, then POST with a JSON body, on one kept-alive TLS connection
    @Test(timeout = 30000)
    public void FR_ENGINE_016_AC1_getAndPostOnOneKeptAliveTlsConnection() throws Exception {
        List<String> secure = Collections.synchronizedList(new ArrayList<String>());
        tlsApp().get("/hello", (req, res) -> {
            secure.add("GET " + req.isSecure());
            res.status(203).header("X-Test", "tls").send("hello");
        });
        app.post("/echo", (req, res) -> {
            secure.add("POST " + req.isSecure());
            Map<?, ?> body = req.body(Map.class);
            res.status(201).send("name=" + body.get("name"));
        });
        int port = app.listen(0).port();
        try (SSLSocket s = Tls.connect(port)) {
            write(s, "GET /hello HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n\r\n");
            String get = readResponse(s.getInputStream());
            assertEquals(get, 203, Http.status(get));
            assertEquals("tls", Http.header(get, "X-Test"));
            assertEquals("hello", Http.body(get));

            String json = "{\"name\":\"\uB098\uB8E8\"}";
            write(s, "POST /echo HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nContent-Type: application/json\r\n"
                    + "Content-Length: " + json.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + json);
            String post = readResponse(s.getInputStream());
            assertEquals(post, 201, Http.status(post));
            assertEquals("name=\uB098\uB8E8", Http.body(post));
        }
        assertEquals(Arrays.asList("GET true", "POST true"), secure);
    }

    /** A TLS WebSocket handshake for {@code /ws} whose Host names the port, with {@code origin} when not null. */
    private static RawWebSocketClient handshake(int port, String origin) throws Exception {
        List<String> lines = new ArrayList<>(Arrays.asList("Sec-WebSocket-Key: " + RawWebSocketClient.KEY,
                "Sec-WebSocket-Version: 13"));
        if (origin != null) {
            lines.add("Origin: " + origin);
        }
        String request = RawWebSocketClient.request("/ws", "Upgrade", lines.toArray(new String[0]))
                .replace("Host: 127.0.0.1\r\n", "Host: 127.0.0.1:" + port + "\r\n");
        return RawWebSocketClient.over(Tls.connect(port), request);
    }

    // FR-ENGINE-016 AC-2: WSS echo of a text and a binary message, the close handshake, and the same-origin rule,
    // which compares the https scheme of a TLS listener
    @Test(timeout = 30000)
    public void FR_ENGINE_016_AC2_webSocketOverTlsEchoesClosesAndChecksTheHttpsOrigin() throws Exception {
        BlockingQueue<String> events = new ArrayBlockingQueue<>(16);
        tlsApp().ws("/ws", (req, ws) -> {
            events.add("open secure=" + req.isSecure());
            ws.onText(ws::sendText);
            ws.onBinary(ws::sendBinary);
            ws.onClose((code, reason) -> events.add("close " + code + " " + reason));
        });
        int port = app.listen(0).port();
        try (RawWebSocketClient c = handshake(port, null)) {
            assertEquals(c.handshake, 101, c.status());
            assertEquals(RawWebSocketClient.ACCEPT, c.header("Sec-WebSocket-Accept"));
            assertEquals("open secure=true", events.poll(5, TimeUnit.SECONDS));
            c.text("h\u00e9llo");
            assertEquals("h\u00e9llo", c.readFrame(RawWebSocketClient.TEXT).text());
            byte[] binary = new byte[70000]; // more than one TLS record each way
            for (int i = 0; i < binary.length; i++) {
                binary[i] = (byte) (i * 31);
            }
            c.frame(true, RawWebSocketClient.BINARY, binary, true);
            assertArrayEquals(binary, c.readFrame(RawWebSocketClient.BINARY).payload);
            c.frame(true, RawWebSocketClient.CLOSE, new byte[] {0x03, (byte) 0xe8, 'b', 'y', 'e'}, true);
            assertEquals(1000, c.readFrame(RawWebSocketClient.CLOSE).closeCode());
            assertEquals("close 1000 bye", events.poll(5, TimeUnit.SECONDS));
            assertTrue("the server ended the connection", c.endOfStream());
        }
        try (RawWebSocketClient c = handshake(port, "https://127.0.0.1:" + port)) {
            assertEquals(c.handshake, 101, c.status());
        }
        try (RawWebSocketClient c = handshake(port, "http://127.0.0.1:" + port)) {
            assertEquals(c.handshake, 403, c.status());
            assertNull(c.header("Sec-WebSocket-Accept"));
        }
    }

    // FR-ENGINE-016 AC-3: the test, not a timer, sends each later event after the client read the one before
    @Test(timeout = 30000)
    public void FR_ENGINE_016_AC3_serverSentEventsArriveWhileTheTlsStreamIsOpen() throws Exception {
        BlockingQueue<SseClient> clients = new ArrayBlockingQueue<>(1);
        BlockingQueue<String> secure = new ArrayBlockingQueue<>(1);
        tlsApp().get("/events", (req, res) -> {
            secure.add(String.valueOf(req.isSecure()));
            SseClient c = res.sse();
            c.send("one");
            clients.add(c);
        });
        int port = app.listen(0).port();
        try (SSLSocket s = Tls.connect(port)) {
            write(s, Http.get("/events"));
            InputStream in = s.getInputStream();
            String head = readUntil(in, "\r\n\r\n");
            assertEquals(head, 200, Http.status(head));
            assertEquals("text/event-stream; charset=UTF-8", Http.header(head, "Content-Type"));
            readUntil(in, "data: one\n\n");
            SseClient c = clients.poll(5, TimeUnit.SECONDS);
            assertTrue("the first event arrived on an open stream", c.isOpen());
            assertEquals("true", secure.poll(5, TimeUnit.SECONDS));
            c.send("two");
            assertFalse(readUntil(in, "data: two\n\n").contains("three"));
            c.send("three");
            readUntil(in, "data: three\n\n");
            c.close();
            assertTrue("the last chunk ends the response", Http.readAll(in).endsWith("0\r\n\r\n"));
        }
    }

    private String secureSeen(int port, String... headers) throws Exception {
        String r = Tls.send(port, Http.get("/s", headers));
        assertEquals(r, 200, Http.status(r));
        return Http.body(r);
    }

    private int secureEcho(RestApp a) {
        a.get("/s", (req, res) -> res.send(String.valueOf(req.isSecure())));
        return a.listen(0).port();
    }

    // FR-ENGINE-016 AC-4: a trusted direct peer decides in both directions
    @Test(timeout = 30000)
    public void FR_ENGINE_016_AC4_aTrustedPeerOverridesIsSecureOnATlsListener() throws Exception {
        for (boolean hops : new boolean[] {true, false}) {
            tlsApp();
            if (hops) {
                app.trustProxyHops(1);
            } else {
                app.trustProxyCidrs("127.0.0.0/8");
            }
            int port = secureEcho(app);
            String client = "X-Forwarded-For: 203.0.113.9";
            assertEquals("false", secureSeen(port, client, "X-Forwarded-Proto: http"));
            assertEquals("true", secureSeen(port, client, "X-Forwarded-Proto: https"));
            assertEquals("true", secureSeen(port, client));
            app.shutdown(2, TimeUnit.SECONDS);
        }
    }

    // FR-ENGINE-016 AC-4: without proxy trust, or from a peer outside the trusted networks, the header is ignored
    @Test(timeout = 30000)
    public void FR_ENGINE_016_AC4_anUntrustedForwardedProtoLeavesIsSecureTrue() throws Exception {
        for (boolean configured : new boolean[] {false, true}) {
            tlsApp();
            if (configured) {
                app.trustProxyCidrs("10.0.0.0/8");
            }
            int port = secureEcho(app);
            assertEquals("true", secureSeen(port, "X-Forwarded-For: 203.0.113.9", "X-Forwarded-Proto: http"));
            app.shutdown(2, TimeUnit.SECONDS);
        }
    }

    private static final Pattern KEY_FILE = Pattern.compile("(?i).*\\.(p12|pfx|jks|bks|keystore|pem|key|crt|cer|der)");

    private static void keyFiles(File dir, List<String> hits) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (f.isDirectory()) {
                keyFiles(f, hits);
            } else if (KEY_FILE.matcher(f.getName()).matches()) {
                hits.add(f.getPath());
            }
        }
    }

    // FR-ENGINE-016 AC-5: the certificate is minutes old, made by keytool in this JVM's run, and no module's source
    // tree holds a key store, key or certificate file
    @Test
    public void FR_ENGINE_016_AC5_theCertificateIsMadeInThisRunAndNoneIsCheckedIn() throws Exception {
        X509Certificate c = TestCertificates.selfSigned();
        long age = System.currentTimeMillis() - c.getNotBefore().getTime();
        long jvmAge = java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime();
        assertTrue("made " + age + " ms ago in a JVM of " + jvmAge + " ms", age <= jvmAge + 2000);

        assertTrue("the scan bites", KEY_FILE.matcher("server.p12").matches());
        File dir = new File(System.getProperty("user.dir")).getAbsoluteFile();
        File root = new File(dir, "settings.gradle").isFile() ? dir : dir.getParentFile();
        List<String> hits = new ArrayList<>();
        int modules = 0;
        for (File module : root.listFiles()) {
            File src = new File(module, "src");
            if (module.getName().startsWith("NaruServe") && src.isDirectory()) {
                modules++;
                keyFiles(src, hits);
            }
        }
        assertTrue("modules scanned: " + modules, modules > 5);
        assertEquals(Collections.emptyList(), hits);
    }
}
