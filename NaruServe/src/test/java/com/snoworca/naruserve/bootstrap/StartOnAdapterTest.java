package com.snoworca.naruserve.bootstrap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.gson.JsonIOException;
import com.snoworca.naruserve.AdapterInUseException;
import com.snoworca.naruserve.AppStartException;
import com.snoworca.naruserve.AppState;
import com.snoworca.naruserve.Configurer;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.ServerHandle;
import com.snoworca.naruserve.internal.DefaultRestApp;
import com.snoworca.naruserve.spi.JsonCodec;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.TestSupport;
import com.snoworca.naruserve.tinyhttpd.TinyHttpdAdapter;
import java.io.File;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Both forms of RestApp.start over the real bootstrap: port, codec, hook, Android rule and a shared adapter. */
public class StartOnAdapterTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    /** One of the two start forms, so that a test checks the same rule on both. */
    private interface Form {
        ServerHandle start(int port, Configurer<RestApp> routes);
    }

    private static final List<Form> FORMS = Arrays.asList(RestApp::start,
            (port, routes) -> RestApp.start(port, new TinyHttpdAdapter(), routes));

    private static Configurer<RestApp> routes(RecordingLogger log) {
        return app -> {
            app.logger(log);
            app.get("/x", (req, res) -> res.send("ok"));
        };
    }

    private static int status(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        c.setRequestProperty("Connection", "close");
        try {
            return c.getResponseCode();
        } finally {
            c.disconnect();
        }
    }

    // FR-DX-016 AC-11
    @Test(timeout = 60000)
    public void FR_DX_016_AC11_aSecondStartOnAnAdapterInUseLeavesTheFirstAppServing() throws Exception {
        TinyHttpdAdapter adapter = new TinyHttpdAdapter();
        ServerHandle first = RestApp.start(0, adapter, routes(new RecordingLogger()));
        Map<String, Object> bound = TestSupport.fieldsOf(adapter);
        try {
            RestApp[] second = new RestApp[1];
            try {
                RestApp.start(0, adapter, app -> second[0] = app);
                fail("the second start was accepted");
            } catch (AdapterInUseException expected) {
                assertEquals(AppState.TERMINATED, second[0].state());
            }
            assertEquals("server and logger stay those of the first app", bound, TestSupport.fieldsOf(adapter));
            assertEquals(AppState.RUNNING, first.state());
            assertEquals(200, status(first.url() + "/x"));
        } finally {
            first.shutdown(2, TimeUnit.SECONDS);
        }
        try {
            RestApp.start(0, adapter, routes(new RecordingLogger()));
            fail("the adapter of an ended app was accepted");
        } catch (AdapterInUseException expected) {
            assertEquals(AppState.TERMINATED, first.state());
        }
    }

    // FR-DX-016 AC-11
    @Test(timeout = 60000)
    public void FR_DX_016_AC11_ofTwoStartsAtTheSameTimeOneServesAndTheOtherIsRefused() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 20; round++) {
                TinyHttpdAdapter adapter = new TinyHttpdAdapter();
                CyclicBarrier together = new CyclicBarrier(2);
                Callable<ServerHandle> start = () -> {
                    together.await();
                    return RestApp.start(0, adapter, routes(new RecordingLogger()));
                };
                ServerHandle serving = null;
                int refused = 0;
                for (Future<ServerHandle> f : pool.invokeAll(Arrays.asList(start, start))) {
                    try {
                        serving = f.get();
                    } catch (ExecutionException e) {
                        assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof AdapterInUseException);
                        refused++;
                    }
                }
                assertEquals(1, refused);
                try {
                    assertEquals(200, status(serving.url() + "/x"));
                } finally {
                    serving.shutdown(2, TimeUnit.SECONDS);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // FR-DX-016 AC-4; FR-DX-012 AC-3
    @Test(timeout = 60000)
    public void FR_DX_016_AC4_bothFormsListenOnTheGivenPortAndRefuseABusyOne() throws Exception {
        for (Form form : FORMS) {
            int port;
            try (ServerSocket busy = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                port = busy.getLocalPort();
                RestApp[] created = new RestApp[1];
                try {
                    form.start(port, app -> created[0] = app);
                    fail("a busy port was accepted");
                } catch (AppStartException expected) {
                    assertEquals(AppState.TERMINATED, created[0].state());
                }
            }
            ServerHandle h = form.start(port, routes(new RecordingLogger()));
            try {
                assertEquals(port, h.port());
                assertEquals(200, status("http://127.0.0.1:" + port + "/x"));
            } finally {
                h.shutdown(2, TimeUnit.SECONDS);
            }
        }
    }

    /** defaultGson() disables Unsafe, so it cannot create this class; a plain Gson can. */
    public static final class NoDefaultConstructor {
        final String name;

        public NoDefaultConstructor(String name) {
            this.name = name;
        }
    }

    // FR-DX-016 AC-3
    @Test
    public void FR_DX_016_AC3_theCodecOfBothCreateFormsIsBuiltFromDefaultGson() throws Exception {
        for (RestApp app : Arrays.asList(RestApp.create(), RestApp.create(new TinyHttpdAdapter()))) {
            JsonCodec codec = ((DefaultRestApp) app).jsonCodec();
            try {
                codec.decode(new StringReader("{\"name\":\"a\"}"), NoDefaultConstructor.class);
                fail("the codec was built without disableJdkUnsafe()");
            } catch (JsonIOException expected) {
                // defaultGson() refuses a class without a no-argument constructor
            }
        }
    }

    /** Child JVM: counts the registered hooks after a start, after the shutdown and after a failed start. */
    public static final class Child {

        public static void main(String[] args) throws Exception {
            for (Form form : FORMS) {
                RecordingLogger log = new RecordingLogger();
                ServerHandle h = form.start(0, routes(log));
                String line = "HOOKS " + hooks();
                h.shutdown(1, TimeUnit.SECONDS);
                line += " " + hooks();
                try {
                    form.start(0, app -> {
                        throw new IllegalStateException("config failed");
                    });
                } catch (IllegalStateException expected) {
                    line += " " + hooks();
                }
                System.out.println(line + " CTRL-C " + log.info().get(0).contains("Ctrl+C"));
            }
        }

        private static int hooks() throws Exception {
            Field f = Class.forName("java.lang.ApplicationShutdownHooks").getDeclaredField("hooks");
            f.setAccessible(true);
            int n = 0;
            for (Object t : ((Map<?, ?>) f.get(null)).keySet()) {
                if (((Thread) t).getName().equals("naruserve-shutdown-hook")) {
                    n++;
                }
            }
            return n;
        }
    }

    private List<String> runChild(String classPath) throws Exception {
        File output = folder.newFile();
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        List<String> command = new ArrayList<>(Arrays.asList(java, "-cp", classPath, Child.class.getName()));
        if (!"1.8".equals(System.getProperty("java.specification.version"))) { // Java 8 has no modules to open
            command.addAll(1, Arrays.asList("--add-opens", "java.base/java.lang=ALL-UNNAMED"));
        }
        Process child = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output).start();
        try {
            assertTrue("the child did not end", child.waitFor(40, TimeUnit.SECONDS));
            List<String> lines = new ArrayList<>();
            for (String l : Files.readAllLines(output.toPath(), StandardCharsets.UTF_8)) {
                if (l.startsWith("HOOKS") || l.contains("Exception")) {
                    lines.add(l);
                }
            }
            return lines;
        } finally {
            child.destroyForcibly();
        }
    }

    // FR-DX-016 AC-4; FR-DX-014 AC-1
    @Test(timeout = 60000)
    public void FR_DX_016_AC4_bothFormsRegisterOneHookAndRemoveItAtShutdown() throws Exception {
        String expected = "HOOKS 1 0 0 CTRL-C true";
        assertEquals(Arrays.asList(expected, expected), runChild(System.getProperty("java.class.path")));
    }

    /** The methods of the platform class that LogcatLogger calls. */
    private static final String LOG_SOURCE = "package android.util; public class Log {"
            + " public static int v(String t, String m) { return 0; } public static int d(String t, String m) { return 0; }"
            + " public static int i(String t, String m) { return 0; } public static int w(String t, String m) { return 0; }"
            + " public static int e(String t, String m) { return 0; }"
            + " public static int e(String t, String m, Throwable x) { return 0; } }";

    // FR-DX-016 AC-4; FR-DX-014 AC-4
    @Test(timeout = 60000)
    public void FR_DX_016_AC4_onAndroidBothFormsRegisterNoHookAndNameNoCtrlC() throws Exception {
        File classes = folder.newFolder();
        File source = new File(folder.newFolder(), "Log.java");
        Files.write(source.toPath(), LOG_SOURCE.getBytes(StandardCharsets.UTF_8));
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.getPath(),
                source.getPath()));
        String expected = "HOOKS 0 0 0 CTRL-C false";
        assertEquals(Arrays.asList(expected, expected),
                runChild(classes + File.pathSeparator + System.getProperty("java.class.path")));
    }
}
