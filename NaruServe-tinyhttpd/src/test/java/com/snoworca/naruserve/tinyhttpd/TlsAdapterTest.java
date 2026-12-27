package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.ServerHandle;
import com.snoworca.naruserve.spi.ServerSettings;
import com.snoworca.naruserve.testing.NoLeftoverThreads;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.TestCertificates;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import com.snoworca.tinyhttpd.ServerConfig;
import com.snoworca.tinyhttpd.TlsConfig;
import com.snoworca.tinyhttpd.http.Filter;
import com.snoworca.tinyhttpd.http.filter.HostAllowlistFilter;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLSocket;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

/** {@code new TinyHttpdAdapter(TlsConfig)}: one TLS listener with the limits of the plain one (FR-ENGINE-015). */
public class TlsAdapterTest {

    // I-015: no naruserve-* thread outlives the test
    @Rule
    public final NoLeftoverThreads noLeftoverThreads = new NoLeftoverThreads();

    /** The TLS side of the socket tests of this module, on the certificate {@link TestCertificates} makes per run. */
    static final class Tls {

        private Tls() {
        }

        static TlsConfig config() throws Exception {
            return TlsConfig.builder()
                    .keyStore(TestCertificates.selfSignedStore(), TestCertificates.PASSWORD.toCharArray()).build();
        }

        /** A connected client socket after its handshake, trusting only the test certificate (10 s read timeout). */
        static SSLSocket connect(int port) throws Exception {
            SSLSocket s = (SSLSocket) TestCertificates.selfSignedClient().getSocketFactory()
                    .createSocket("127.0.0.1", port);
            try {
                s.setSoTimeout(10000);
                s.startHandshake();
                return s;
            } catch (IOException | RuntimeException e) {
                s.close();
                throw e;
            }
        }

        /** Writes {@code raw} as UTF-8 over a new TLS connection and reads until the server closes. */
        static String send(int port, String raw) throws Exception {
            try (SSLSocket s = connect(port)) {
                s.getOutputStream().write(raw.getBytes(StandardCharsets.UTF_8));
                s.getOutputStream().flush();
                return Http.readAll(s.getInputStream());
            }
        }
    }

    private final List<TinyHttpdAdapter> adapters = new ArrayList<>();
    private RestApp app;

    @After
    public void stop() {
        if (app != null) {
            app.shutdown(2, TimeUnit.SECONDS);
        }
        for (TinyHttpdAdapter a : adapters) {
            Http.stopQuietly(a);
        }
    }

    private TinyHttpdAdapter track(TinyHttpdAdapter adapter) {
        adapters.add(adapter);
        return adapter;
    }

    // FR-ENGINE-015 AC-2
    @Test
    public void FR_ENGINE_015_AC2_aNullConfigurationIsRefusedByTheConstructor() {
        try {
            new TinyHttpdAdapter((TlsConfig) null);
            fail("null was accepted");
        } catch (NullPointerException expected) {
            assertEquals("tls", expected.getMessage());
        }
    }

    // FR-ENGINE-015 AC-3: one listener, which serves the certificate of tls and never hands plain HTTP to a route
    @Test(timeout = 30000)
    public void FR_ENGINE_015_AC3_listenOpensOneTlsListenerThatServesNoPlainHttp() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        TlsConfig tls = Tls.config();
        TinyHttpdAdapter adapter = track(new TinyHttpdAdapter(tls));
        app = Http.app(adapter, new RecordingLogger());
        app.get("/x", (req, res) -> {
            handled.incrementAndGet();
            res.send("ok");
        });
        ServerHandle handle = app.listen(0);

        assertEquals(1, adapter.config().listeners.size());
        assertSame(tls, adapter.config().listeners.get(0).tls);
        assertEquals(1, Http.threads("tinyhttpd-acceptor-" + handle.port()).size());

        String plain;
        try {
            plain = Http.send(handle.port(), Http.get("/x"));
        } catch (IOException refused) {
            plain = "";
        }
        assertFalse(plain, plain.startsWith("HTTP/1.1 200"));
        assertEquals("a plain request reached the route", 0, handled.get());

        try (SSLSocket s = Tls.connect(handle.port())) {
            assertArrayEquals(TestCertificates.selfSigned().getEncoded(),
                    s.getSession().getPeerCertificates()[0].getEncoded());
        }
        assertEquals(200, Http.status(Tls.send(handle.port(), Http.get("/x"))));
        assertEquals(1, handled.get());
    }

    /** Objects made per bind, which can only be compared by their class. */
    private static final Set<String> PER_BIND = new HashSet<>(
            Arrays.asList("handler", "errorHandler", "logger", "threadFactory"));

    private static HostAllowlistFilter onlyFilter(ServerConfig config) {
        List<Filter> filters = config.filters;
        assertEquals(1, filters.size());
        return (HostAllowlistFilter) filters.get(0);
    }

    // FR-ENGINE-015 AC-4: every field of the engine configuration, so a limit the engine gains later is compared too
    @Test(timeout = 20000)
    public void FR_ENGINE_015_AC4_theEngineConfigurationDiffersOnlyInTls() throws Exception {
        ServerSettings settings = Http.settings().allowedHosts("device.local").maxHeaderSize(9000).maxHeaderCount(41)
                .maxRequestLineLength(5000).headerTimeoutMillis(4001).bodyReadTimeoutMillis(4002)
                .writeTimeoutMillis(4003).minBodyRate(77).maxWorkers(5).maxSseStreams(3).maxConnections(33)
                .maxUpgradedConnections(4).maxConnectionsPerAddress(21).build();
        TlsConfig tls = Tls.config();
        TinyHttpdAdapter secure = track(new TinyHttpdAdapter(tls));
        TinyHttpdAdapter plain = track(new TinyHttpdAdapter());
        secure.bind(settings, Http.ok(ex -> { }));
        plain.bind(settings, Http.ok(ex -> { }));
        ServerConfig a = secure.config();
        ServerConfig b = plain.config();

        assertSame(tls, a.tls);
        assertNull(b.tls);
        assertEquals(1, a.listeners.size());
        assertEquals(1, b.listeners.size());
        assertSame(tls, a.listeners.get(0).tls);
        assertNull(b.listeners.get(0).tls);
        assertEquals(b.listeners.get(0).bindAddress, a.listeners.get(0).bindAddress);
        assertEquals(b.listeners.get(0).port, a.listeners.get(0).port);
        for (String host : new String[] {"device.local", "localhost", "127.0.0.1", "evil.example"}) {
            assertEquals(host, onlyFilter(b).isAllowed(host), onlyFilter(a).isAllowed(host));
        }
        assertTrue(onlyFilter(a).isAllowed("device.local"));

        int compared = 0;
        for (Field f : ServerConfig.class.getDeclaredFields()) {
            if (f.isSynthetic() || Modifier.isStatic(f.getModifiers())
                    || Arrays.asList("tls", "listeners", "filters").contains(f.getName())) {
                continue;
            }
            f.setAccessible(true);
            Object x = f.get(a);
            Object y = f.get(b);
            if (PER_BIND.contains(f.getName())) {
                assertSame(f.getName(), y.getClass(), x.getClass());
            } else {
                assertEquals(f.getName(), y, x);
            }
            compared++;
        }
        assertTrue("the configuration was scanned: " + compared, compared > 25);
        assertEquals(5 + 3, a.getMaxWorkers());
        assertEquals(4003, a.getWriteTimeout());
    }

    // FR-ENGINE-015 AC-5: the no-argument constructor builds no TLS and answers plain HTTP.
    // FR-ENGINE-015 AC-7: req.isSecure() is false there, unless the proxy trust rule reports https
    @Test(timeout = 20000)
    public void FR_ENGINE_015_AC5_AC7_theNoArgumentConstructorKeepsPlainHttp() throws Exception {
        TinyHttpdAdapter adapter = track(new TinyHttpdAdapter());
        app = Http.app(adapter, new RecordingLogger());
        app.trustProxyHops(1);
        app.get("/s", (req, res) -> res.send(String.valueOf(req.isSecure())));
        int port = app.listen(0).port();
        assertNull(adapter.config().tls);
        assertNull(adapter.config().listeners.get(0).tls);
        String direct = Http.send(port, Http.get("/s"));
        assertEquals(direct, 200, Http.status(direct));
        assertEquals("false", Http.body(direct));
        assertEquals("true", Http.body(Http.send(port,
                Http.get("/s", "X-Forwarded-For: 203.0.113.9", "X-Forwarded-Proto: https"))));
    }

    // FR-ENGINE-015 AC-6
    @Test(timeout = 20000)
    public void FR_ENGINE_015_AC6_isSecureNeverChangesOverTheAdaptersLife() throws Exception {
        TinyHttpdAdapter secure = track(new TinyHttpdAdapter(Tls.config()));
        TinyHttpdAdapter plain = track(new TinyHttpdAdapter());
        assertTrue("before bind", secure.isSecure());
        assertFalse("before bind", plain.isSecure());
        secure.bind(Http.settings().build(), Http.ok(ex -> { }));
        plain.bind(Http.settings().build(), Http.ok(ex -> { }));
        assertTrue("bound", secure.isSecure());
        assertFalse("bound", plain.isSecure());
        secure.stop(1, TimeUnit.SECONDS);
        plain.stop(1, TimeUnit.SECONDS);
        assertTrue("stopped", secure.isSecure());
        assertFalse("stopped", plain.isSecure());
    }
}
