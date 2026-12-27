package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.spi.AppFactory;
import com.snoworca.naruserve.testing.SettingsCapturingAdapter;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class AppFactoryLoaderTest {

    private static final String SERVICES = "META-INF/services/" + AppFactory.class.getName();

    /** Fake provider; its app is a constant so the test can check identity. */
    public static final class OneFactory implements AppFactory {
        static final RestApp APP = new DefaultRestApp();

        @Override
        public RestApp create() {
            return APP;
        }
    }

    public static final class OtherFactory implements AppFactory {
        @Override
        public RestApp create() {
            return new DefaultRestApp();
        }
    }

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    /** Writes a services file listing {@code providers} under {@code root} and returns {@code root}. */
    private static File servicesRoot(File root, Class<?>... providers) throws IOException {
        File services = new File(root, SERVICES);
        assertTrue(services.getParentFile().mkdirs());
        StringBuilder sb = new StringBuilder();
        for (Class<?> p : providers) {
            sb.append(p.getName()).append('\n');
        }
        try (OutputStream out = new java.io.FileOutputStream(services)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        return root;
    }

    /** A loader that sees a services file listing {@code providers} only in a fresh temp dir. */
    private ClassLoader loaderWith(Class<?>... providers) throws IOException {
        return new URLClassLoader(new URL[] {servicesRoot(temp.newFolder(), providers).toURI().toURL()},
                AppFactoryLoaderTest.class.getClassLoader());
    }

    /** Runs in a loader of its own, where RestApp's loader sees the services file of the test. */
    public static final class Entry {

        /** What create(), create(adapter) and start(0, adapter, routes) did, then the number of routes calls. */
        public static List<String> outcomes() {
            int[] calls = new int[1];
            List<String> out = new ArrayList<>();
            out.add(outcome(() -> RestApp.create()));
            out.add(outcome(() -> RestApp.create(new SettingsCapturingAdapter())));
            out.add(outcome(() -> RestApp.start(0, new SettingsCapturingAdapter(), app -> calls[0]++)));
            out.add(String.valueOf(calls[0]));
            return out;
        }

        private static String outcome(Runnable call) {
            try {
                call.run();
                return "returned";
            } catch (RuntimeException e) {
                return e.getClass().getSimpleName() + ": " + e.getMessage();
            }
        }
    }

    /**
     * The result of the static no-argument {@code method} of {@code entry}, loaded with the whole test class path and a
     * services file for {@code providers} (written under {@code root}) in one loader of its own, as an app sees them.
     */
    public static Object callWithProviders(File root, Class<?> entry, String method, Class<?>... providers)
            throws Exception {
        List<URL> urls = new ArrayList<>();
        urls.add(servicesRoot(root, providers).toURI().toURL());
        for (String path : System.getProperty("java.class.path").split(File.pathSeparator)) {
            urls.add(new File(path).toURI().toURL());
        }
        try (URLClassLoader own = new URLClassLoader(urls.toArray(new URL[0]),
                ClassLoader.getSystemClassLoader().getParent())) {
            return own.loadClass(entry.getName()).getMethod(method).invoke(null);
        }
    }

    private List<?> outcomesWith(Class<?>... providers) throws Exception {
        return (List<?>) callWithProviders(temp.newFolder(), Entry.class, "outcomes", providers);
    }

    // FR-DX-016 AC-5: no provider and two providers give the exception of create(), and routes never runs
    @Test
    public void FR_DX_016_AC5_withoutExactlyOneProviderTheAdapterFormsThrowTheCreateError() throws Exception {
        for (Class<?>[] providers : new Class<?>[][] {{}, {OneFactory.class, OtherFactory.class}}) {
            List<?> outcomes = outcomesWith(providers);
            String create = (String) outcomes.get(0);
            assertTrue(create, create.startsWith("IllegalStateException: "));
            assertEquals(Arrays.asList(create, create, create, "0"), outcomes);
        }
    }

    // FR-DX-016 AC-5: the UnsupportedOperationException of a create()-only provider passes unchanged
    @Test
    public void FR_DX_016_AC5_aProviderOfCreateAloneThrowsItsUnsupportedOperationException() throws Exception {
        String refusal = null;
        try {
            new OneFactory().create(new SettingsCapturingAdapter());
        } catch (UnsupportedOperationException e) {
            refusal = "UnsupportedOperationException: " + e.getMessage();
        }
        assertEquals(Arrays.asList("returned", refusal, refusal, "0"), outcomesWith(OneFactory.class));
    }

    // SDS-AC-12; FR-APP-001 AC-2
    @Test
    public void sdsAc12_FR_APP_001_AC2_oneProviderReturnsWhatItsCreateReturned() throws Exception {
        assertSame(OneFactory.APP, AppFactoryLoader.create(loaderWith(OneFactory.class)));
    }

    // SDS-AC-13; FR-APP-001 AC-3
    @Test
    public void sdsAc13_FR_APP_001_AC3_noProviderNamesTheModuleAndTheBuilder() throws Exception {
        try {
            AppFactoryLoader.create(loaderWith());
            fail("no provider");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("com.snoworca.naruserve:naruserve"));
            assertTrue(e.getMessage(), e.getMessage().contains("RestApp.builder()"));
        }
    }

    // FR-ENGINE-009 AC-5: its no-TinyHttpd/Gson-reference half is the checkClassReferences build task
    // SDS-AC-13; FR-APP-001 AC-3
    @Test
    public void sdsAc13_FR_APP_001_AC3_restAppCreateThrowsInTheApiTestRun() {
        try {
            RestApp.create();
            fail("no provider on the NaruServe-api test class path");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("com.snoworca.naruserve:naruserve"));
            assertTrue(e.getMessage(), e.getMessage().contains("RestApp.builder()"));
        }
    }

    // SDS-AC-13; FR-APP-001 AC-2
    @Test
    public void sdsAc13_FR_APP_001_AC2_restAppCreateIgnoresTheContextClassLoader() throws Exception {
        Thread t = Thread.currentThread();
        ClassLoader saved = t.getContextClassLoader();
        t.setContextClassLoader(loaderWith(OneFactory.class));
        try {
            RestApp.create();
            fail("the context class loader must not be consulted");
        } catch (IllegalStateException expected) {
        } finally {
            t.setContextClassLoader(saved);
        }
    }

    // SDS-AC-14; FR-APP-001 AC-4
    @Test
    public void sdsAc14_FR_APP_001_AC4_twoProvidersAreBothNamed() throws Exception {
        try {
            AppFactoryLoader.create(loaderWith(OneFactory.class, OtherFactory.class));
            fail("two providers");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(OneFactory.class.getName()));
            assertTrue(e.getMessage(), e.getMessage().contains(OtherFactory.class.getName()));
        }
    }

    // SDS-AC-15; FR-APP-001 AC-5
    @Test
    public void sdsAc15_FR_APP_001_AC5_servicesFileExistsOnlyInTheTempDir() throws Exception {
        assertNull(AppFactoryLoaderTest.class.getClassLoader().getResource(SERVICES));
        assertFalse(AppFactory.class.getClassLoader().getResources(SERVICES).hasMoreElements());
        ClassLoader dedicated = loaderWith(OneFactory.class);
        URL found = dedicated.getResource(SERVICES);
        assertTrue(String.valueOf(found), found != null
                && found.toString().startsWith(temp.getRoot().toURI().toURL().toString()));
        // Fake providers are test classes, not testFixtures: the testFixtures loader path holds no AppFactory.
        assertTrue(OneFactory.class.getProtectionDomain().getCodeSource().getLocation().toString()
                .replace('\\', '/').endsWith("/java/test/"));
    }
}
