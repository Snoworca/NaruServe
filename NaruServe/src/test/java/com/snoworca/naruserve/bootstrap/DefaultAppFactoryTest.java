package com.snoworca.naruserve.bootstrap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.AppState;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.ServerHandle;
import com.snoworca.naruserve.gson.GsonJsonCodec;
import com.snoworca.naruserve.internal.DefaultRestApp;
import com.snoworca.naruserve.spi.AppFactory;
import com.snoworca.naruserve.spi.ExchangeHandler;
import com.snoworca.naruserve.spi.HttpAdapter;
import com.snoworca.naruserve.spi.JsonCodec;
import com.snoworca.naruserve.spi.ServerSettings;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.SettingsCapturingAdapter;
import com.snoworca.naruserve.testing.TestCertificates;
import com.snoworca.naruserve.testing.TestSupport;
import com.snoworca.naruserve.tinyhttpd.TinyHttpdAdapter;
import com.snoworca.tinyhttpd.TlsConfig;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.net.ssl.HttpsURLConnection;
import org.junit.Test;

/** RestApp.create() through the one provider. SDS-AC-n cites docs/sds/2026-10-19.naruserve.naruserve-v1-wave-5-7.sds.md. */
public class DefaultAppFactoryTest {

    private static final String SERVICES = "META-INF/services/com.snoworca.naruserve.spi.AppFactory";

    /** The POJO the echo route decodes. */
    public static final class Named {
        public String name;
    }

    // SDS-AC-4; FR-ENGINE-009 AC-1
    @Test
    public void sdsAc4_FR_ENGINE_009_AC1_serviceLoaderFindsExactlyDefaultAppFactoryAndCreateGivesNewApps()
            throws Exception {
        assertTrue(Modifier.isPublic(DefaultAppFactory.class.getModifiers()));
        assertTrue(Modifier.isPublic(DefaultAppFactory.class.getConstructor().getModifiers()));
        List<AppFactory> found = new ArrayList<>();
        for (AppFactory f : ServiceLoader.load(AppFactory.class, RestApp.class.getClassLoader())) {
            found.add(f);
        }
        assertEquals(1, found.size());
        assertSame(DefaultAppFactory.class, found.get(0).getClass());

        RestApp first = RestApp.create();
        RestApp second = RestApp.create();
        assertNotSame(first, second);
        assertEquals(AppState.NEW, first.state());
        assertEquals(AppState.NEW, second.state());
    }

    // SDS-AC-5; FR-ENGINE-009 AC-2
    @Test(timeout = 20000)
    public void sdsAc5_FR_ENGINE_009_AC2_createdAppEchoesJsonOverASocketThroughTinyHttpdAndGson() throws Exception {
        RestApp app = RestApp.create();
        assertSame(TinyHttpdAdapter.class, adapterOf(app).getClass());
        assertSame(GsonJsonCodec.class, ((DefaultRestApp) app).jsonCodec().getClass());

        app.post("/echo", (req, res) -> res.json(req.body(Named.class)));
        int port = app.listen(0).port();
        try {
            String ok = post(port, "{\"name\":\"a\"}");
            assertEquals(ok, "HTTP/1.1 200", ok.substring(0, 12));
            assertTrue(ok, ok.endsWith("\r\n\r\n{\"name\":\"a\"}"));
            // defaultGson() is strict: the lenient form a plain new Gson() accepts is a 400.
            String lenient = post(port, "{name:'a'}");
            assertEquals(lenient, "HTTP/1.1 400", lenient.substring(0, 12));
        } finally {
            app.shutdown(2, TimeUnit.SECONDS);
        }
    }

    private static HttpAdapter adapterOf(RestApp app) {
        try {
            Field adapter = DefaultRestApp.class.getDeclaredField("adapter");
            adapter.setAccessible(true);
            return (HttpAdapter) adapter.get(app);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    // FR-DX-016 AC-3; its logger half is DefaultLoggerTest
    @Test
    public void FR_DX_016_AC3_createOnAnAdapterGivesANewAppWithThatAdapterAndTheGsonCodec() throws Exception {
        TinyHttpdAdapter adapter = new TinyHttpdAdapter();
        RestApp app = RestApp.create(adapter);
        assertEquals(AppState.NEW, app.state());
        assertSame(adapter, adapterOf(app));
        assertNotSame(app, RestApp.create(adapter));
        JsonCodec codec = ((DefaultRestApp) app).jsonCodec();
        assertSame(GsonJsonCodec.class, codec.getClass());
        assertEquals("a", codec.<Named>decode(new StringReader("{\"name\":\"a\"}"), Named.class).name);
        try {
            codec.decode(new StringReader("{name:'a'}"), Named.class);
            fail("defaultGson() is strict, so the lenient form must fail");
        } catch (Exception expected) {
            // the message is the codec's own
        }
    }

    // FR-DX-016 AC-7
    @Test
    public void FR_DX_016_AC7_theFormsWithoutAnAdapterStillUseANewPlainTinyHttpdAdapter() throws Exception {
        HttpAdapter first = adapterOf(RestApp.create());
        assertSame(TinyHttpdAdapter.class, first.getClass());
        assertEquals(false, first.isSecure());
        assertNotSame(first, adapterOf(RestApp.create()));
        HttpAdapter[] started = new HttpAdapter[1];
        ServerHandle h = RestApp.start(0, app -> {
            app.logger(new RecordingLogger());
            started[0] = adapterOf(app);
        });
        h.shutdown(2, TimeUnit.SECONDS);
        assertSame(TinyHttpdAdapter.class, started[0].getClass());
        assertEquals(false, started[0].isSecure());
        assertEquals("http://127.0.0.1:" + h.port(), h.url());
    }

    // FR-DX-016 AC-4; the hook half is StartBootstrapTest
    @Test
    public void FR_DX_016_AC4_startRunsTheRoutesOnceInNewThenListensOnTheGivenAdapterAndLogsTheLine() {
        SettingsCapturingAdapter adapter = new SettingsCapturingAdapter();
        RecordingLogger log = new RecordingLogger();
        List<String> seen = new ArrayList<>();
        RestApp[] created = new RestApp[1];
        ServerHandle h = RestApp.start(0, adapter, app -> {
            created[0] = app;
            app.logger(log);
            seen.add(app.state() + " " + adapterOf(app).equals(adapter) + " binds=" + adapter.binds.size());
        });
        assertEquals(Arrays.asList("NEW true binds=0"), seen);
        assertEquals(1, adapter.binds.size());
        assertEquals(0, adapter.binds.get(0).port());
        assertEquals(AppState.RUNNING, h.state());
        assertEquals("http://127.0.0.1:8080", h.url());
        assertEquals(Arrays.asList("Listening on http://127.0.0.1:8080 (this device only). Press Ctrl+C to stop."),
                log.info());
        h.shutdown(1, TimeUnit.SECONDS);
        assertEquals(AppState.TERMINATED, created[0].state());
    }

    // FR-DX-016 AC-4: a failing lambda and a failing listen end the app and pass the same exception
    @Test
    public void FR_DX_016_AC4_aFailingLambdaOrListenEndsTheAppAndIsRethrown() {
        IllegalStateException boom = new IllegalStateException("boom");
        RestApp[] created = new RestApp[1];
        SettingsCapturingAdapter unused = new SettingsCapturingAdapter();
        try {
            RestApp.start(0, unused, app -> {
                created[0] = app;
                throw boom;
            });
            fail("the lambda failure was swallowed");
        } catch (IllegalStateException e) {
            assertSame(boom, e);
        }
        assertEquals(0, unused.binds.size());
        assertEquals(AppState.TERMINATED, created[0].state());

        SettingsCapturingAdapter refusing = new SettingsCapturingAdapter() {
            @Override
            public void bind(ServerSettings s, ExchangeHandler h) {
                throw boom;
            }
        };
        try {
            RestApp.start(0, refusing, app -> created[0] = app);
            fail("the listen failure was swallowed");
        } catch (IllegalStateException e) {
            assertSame(boom, e);
        }
        assertEquals(AppState.TERMINATED, created[0].state());
    }

    // FR-DX-016 AC-8
    @Test(timeout = 60000)
    public void FR_DX_016_AC8_startOnATlsAdapterLogsHttpsAndServesAnHttpsRequest() throws Exception {
        TlsConfig tls = TlsConfig.builder()
                .keyStore(TestCertificates.selfSignedStore(), TestCertificates.PASSWORD.toCharArray()).build();
        RecordingLogger log = new RecordingLogger();
        ServerHandle h = RestApp.start(0, new TinyHttpdAdapter(tls), app -> app.logger(log)
                .get("/x", (req, res) -> res.send("ok")));
        try {
            assertEquals("https://127.0.0.1:" + h.port(), h.url());
            assertEquals(Arrays.asList("Listening on " + h.url() + " (this device only). Press Ctrl+C to stop."),
                    log.info());
            HttpsURLConnection c = (HttpsURLConnection) new URL(h.url() + "/x").openConnection();
            c.setSSLSocketFactory(TestCertificates.selfSignedClient().getSocketFactory());
            c.setConnectTimeout(5000);
            c.setReadTimeout(10000);
            assertEquals(200, c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                assertEquals("ok", new String(readAll(in), StandardCharsets.UTF_8));
            } finally {
                c.disconnect();
            }
        } finally {
            h.shutdown(2, TimeUnit.SECONDS);
        }
    }

    // FR-DX-016 AC-6, AC-9: the override is declared by the provider itself, in a Java 8 class file
    @Test
    public void FR_DX_016_AC6_AC9_theProviderOverridesCreateOnAnAdapterInAJava8ClassFile() throws Exception {
        assertSame(DefaultAppFactory.class,
                DefaultAppFactory.class.getMethod("create", HttpAdapter.class).getDeclaringClass());
        assertEquals(52, TestSupport.classFileMajorVersion(DefaultAppFactory.class));
    }

    // SDS-AC-7; FR-ENGINE-009 AC-4, FR-ENGINE-009 AC-1; FR-DX-016 AC-6
    @Test
    public void sdsAc7_FR_ENGINE_009_AC4_jarHoldsTheConsumerRulesAndTheServicesFile() throws Exception {
        String jar = System.getProperty("naruserve.bootstrapJar");
        assertNotNull("naruserve.bootstrapJar is not set", jar);
        try (ZipFile zip = new ZipFile(new File(jar))) {
            // Whole lines, so a rule that is commented out does not count.
            List<String> rules = Arrays.asList(read(zip, "META-INF/proguard/naruserve-bootstrap.pro").split("\\R"));
            assertTrue(rules.toString(), rules.contains(
                    "-keep class com.snoworca.naruserve.bootstrap.DefaultAppFactory { public <init>(); public com.snoworca.naruserve.RestApp create();"
                            + " public com.snoworca.naruserve.RestApp create(com.snoworca.naruserve.spi.HttpAdapter); }"));
            assertTrue(rules.toString(), rules.contains("-keepnames class com.snoworca.naruserve.spi.AppFactory"));
            // FR-ENGINE-009 AC-4: both classes are created by name, so R8 sees no instantiation and must keep their methods.
            assertTrue(rules.toString(), rules.contains(
                    "-keep class com.snoworca.naruserve.logcat.LogcatLogger { public <init>(); public <methods>; }"));
            assertEquals("com.snoworca.naruserve.bootstrap.DefaultAppFactory", read(zip, SERVICES).trim());
        }
    }

    private static String read(ZipFile zip, String name) throws IOException {
        ZipEntry e = zip.getEntry(name);
        assertNotNull(name + " is missing from the jar", e);
        try (InputStream in = zip.getInputStream(e)) {
            return new String(readAll(in), StandardCharsets.UTF_8);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        for (int n; (n = in.read(b)) >= 0; ) {
            buf.write(b, 0, n);
        }
        return buf.toByteArray();
    }

    private static String post(int port, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        String head = "POST /echo HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: "
                + body.length + "\r\nConnection: close\r\n\r\n";
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            s.setSoTimeout(10000);
            OutputStream out = s.getOutputStream();
            out.write(head.getBytes(StandardCharsets.ISO_8859_1));
            out.write(body);
            out.flush();
            return new String(readAll(s.getInputStream()), StandardCharsets.UTF_8);
        }
    }
}
