package com.snoworca.naruserve.bootstrap;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.ConsoleLogger;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.spi.HttpAdapter;
import com.snoworca.naruserve.tinyhttpd.TinyHttpdAdapter;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The platform default logger. SDS-AC-n cites docs/sds/2026-10-19.naruserve.naruserve-v1-wave-5-7.sds.md. */
public class DefaultLoggerTest {

    private static final String FAKE_LOG = "package android.util;\n"
            + "public final class Log {\n"
            + "  public static int v(String t, String m) { return 0; }\n"
            + "  public static int d(String t, String m) { return 0; }\n"
            + "  public static int i(String t, String m) { return 0; }\n"
            + "  public static int w(String t, String m) { return 0; }\n"
            + "  public static int e(String t, String m) { return 0; }\n"
            + "  public static int e(String t, String m, Throwable x) { return 0; }\n"
            + "}\n";

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    // SDS-AC-6; FR-ENGINE-009 AC-3
    @Test
    public void sdsAc6_FR_ENGINE_009_AC3_withoutAndroidLogTheAppLoggerIsConsole() throws Exception {
        try {
            Class.forName("android.util.Log", false, DefaultAppFactory.class.getClassLoader());
            fail("android.util.Log is on the JVM test class path");
        } catch (ClassNotFoundException expected) {
            // the JVM case
        }
        assertSame(ConsoleLogger.class, RestApp.create().logger().getClass());
        assertSame(ConsoleLogger.class, DefaultAppFactory.defaultLogger(DefaultAppFactory.class.getClassLoader())
                .getClass());
    }

    /**
     * The logger class name of an app from {@code DefaultAppFactory.create()}, or with {@code onAdapter} from
     * {@code create(HttpAdapter)}, loaded through a dedicated loader: the
     * test class path minus this module's test classes, plus the fake Log, minus NaruServe-logcat unless
     * {@code withLogcat}; parent null keeps the application loader (and its classes) out.
     */
    private String loggerThroughFakeAndroid(boolean withLogcat, boolean onAdapter) throws Exception {
        File src = temp.newFolder();
        File out = temp.newFolder();
        File logSource = new File(src, "Log.java");
        Files.write(logSource.toPath(), FAKE_LOG.getBytes(StandardCharsets.UTF_8));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-d", out.getPath(), logSource.getPath()));

        File testClasses = new File(DefaultLoggerTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<URL> urls = new ArrayList<>();
        urls.add(out.toURI().toURL());
        int logcatEntries = 0;
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            File f = new File(entry);
            boolean logcat = f.getPath().contains("NaruServe-logcat");
            logcatEntries += logcat ? 1 : 0;
            if (!f.getAbsoluteFile().equals(testClasses.getAbsoluteFile()) && (withLogcat || !logcat)) {
                urls.add(f.toURI().toURL());
            }
        }
        assertTrue("NaruServe-logcat is on the test class path (test scope only)", logcatEntries > 0);
        try (URLClassLoader dedicated = new URLClassLoader(urls.toArray(new URL[0]), null)) {
            Class<?> factory = dedicated.loadClass(DefaultAppFactory.class.getName());
            assertTrue(factory != DefaultAppFactory.class);
            Object provider = factory.getConstructor().newInstance();
            Object app = onAdapter
                    ? factory.getMethod("create", dedicated.loadClass(HttpAdapter.class.getName())).invoke(provider,
                            dedicated.loadClass(TinyHttpdAdapter.class.getName()).getConstructor().newInstance())
                    : factory.getMethod("create").invoke(provider);
            return dedicated.loadClass(RestApp.class.getName()).getMethod("logger").invoke(app).getClass().getName();
        }
    }

    // SDS-AC-6; FR-ENGINE-009 AC-3
    @Test
    public void sdsAc6_FR_ENGINE_009_AC3_throughALoaderWithAFakeAndroidLogTheAppLoggerIsLogcat() throws Exception {
        assertEquals("com.snoworca.naruserve.logcat.LogcatLogger", loggerThroughFakeAndroid(true, false));
    }

    // FR-ENGINE-009 AC-3: on Android without NaruServe-logcat (NaruServe alone) the bootstrap keeps the console logger
    @Test
    public void fr_ENGINE_009_AC3_withAFakeAndroidLogButNoLogcatModuleTheAppLoggerIsConsole() throws Exception {
        assertEquals(ConsoleLogger.class.getName(), loggerThroughFakeAndroid(false, false));
    }

    // FR-DX-016 AC-3: create(HttpAdapter) picks the logger by the rule of create()
    @Test
    public void FR_DX_016_AC3_anAppOnAGivenAdapterGetsTheLoggerOfCreate() throws Exception {
        assertSame(ConsoleLogger.class, RestApp.create(new TinyHttpdAdapter()).logger().getClass());
        assertEquals("com.snoworca.naruserve.logcat.LogcatLogger", loggerThroughFakeAndroid(true, true));
        assertEquals(ConsoleLogger.class.getName(), loggerThroughFakeAndroid(false, true));
    }
}
