package com.snoworca.naruserve;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import com.snoworca.naruserve.testing.TestSupport;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The public ContentSource type and the Response overloads that take one. */
public class ContentSourceApiTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    /**
     * A source whose byte at position p is (byte) p, made while it is read, so any length costs no memory. It records
     * each call of a source method and each skip of an opened stream.
     */
    static class RecordingSource implements ContentSource {
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final long length;
        final long modified;
        final @Nullable String etag;
        /** Where the content ends; differs from {@link #length} only for a source of unknown length. */
        final long end;

        RecordingSource(long length, long modified, @Nullable String etag) {
            this(length, modified, etag, length);
        }

        RecordingSource(long length, long modified, @Nullable String etag, long end) {
            this.length = length;
            this.modified = modified;
            this.etag = etag;
            this.end = end;
        }

        @Override
        public long length() {
            calls.add("length");
            return length;
        }

        @Override
        public long lastModified() {
            calls.add("lastModified");
            return modified;
        }

        @Override
        public @Nullable String etag() {
            calls.add("etag");
            return etag;
        }

        @Override
        public InputStream open(long offset) throws IOException {
            calls.add("open(" + offset + ")");
            return new InputStream() {
                private long at = offset;

                @Override
                public int read() {
                    return at >= end ? -1 : (int) (at++ & 0xff);
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    if (at >= end) {
                        return -1;
                    }
                    int n = (int) Math.min(len, end - at);
                    for (int i = 0; i < n; i++) {
                        b[off + i] = (byte) at++;
                    }
                    return n;
                }

                @Override
                public long skip(long n) throws IOException {
                    calls.add("skip(" + n + ")");
                    return super.skip(n);
                }
            };
        }

        /** The recorded {@code open} and {@code skip} calls. */
        List<String> bodyCalls() {
            return new ArrayList<>(calls).stream().filter(c -> c.startsWith("open") || c.startsWith("skip"))
                    .collect(Collectors.toList());
        }
    }

    /** The bytes {@code from} (inclusive) to {@code to} (exclusive) of a RecordingSource. */
    static byte[] content(int from, int to) {
        byte[] b = new byte[to - from];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) (from + i);
        }
        return b;
    }

    private static RecordingSource source() {
        return new RecordingSource(300, 1700000000123L, "\"v1\"");
    }

    interface Call {
        void on(Response res) throws Exception;
    }

    /** What {@code call} throws inside a handler, which must leave the response uncommitted. */
    static Throwable refusal(Call call) {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean committed = new AtomicBoolean();
        TestApp t = TestApp.create();
        t.app().get("/", (req, res) -> {
            try {
                call.on(res);
            } catch (Exception e) {
                thrown.set(e);
                committed.set(res.isCommitted());
                res.send("refused");
            }
        });
        ClientResponse r = t.send("GET", "/");
        assertNotNull("the call was not refused: " + r.status(), thrown.get());
        assertFalse("refused after the commit", committed.get());
        assertEquals("refused", r.text());
        assertNull(r.header("Content-Disposition"));
        return thrown.get();
    }

    @Test
    public void IR_HTTP_016_AC1_contentSourceDeclaresExactlyTheFiveMethods() throws Exception { // IR-HTTP-016 AC-1
        assertTrue(ContentSource.class.isInterface());
        assertTrue(Modifier.isPublic(ContentSource.class.getModifiers()));
        List<String> declared = new ArrayList<>();
        for (java.lang.reflect.Method m : ContentSource.class.getDeclaredMethods()) {
            if (!m.isSynthetic()) {
                declared.add((m.isDefault() ? "default " : "") + m.getReturnType().getName() + " " + m.getName()
                        + Arrays.toString(m.getParameterTypes()) + Arrays.toString(m.getExceptionTypes()));
            }
        }
        String io = "[class java.io.IOException]";
        assertEquals(new TreeSet<>(Arrays.asList("long length[][]", "long lastModified[][]",
                "java.lang.String etag[][]", "java.io.InputStream open[long]" + io, "default void close[]" + io)),
                new TreeSet<>(declared));
        assertTrue(ContentSource.class.getMethod("etag").getAnnotatedReturnType().isAnnotationPresent(Nullable.class));
        RecordingSource s = source();
        s.close();
        assertEquals(Collections.emptyList(), s.calls);
    }

    @Test
    public void IR_HTTP_016_AC3_fileSendsTheTypeNosniffAndTheBytes() { // IR-HTTP-016 AC-3
        TestApp t = TestApp.create();
        t.app().get("/v", (req, res) -> res.file(source(), "video/mp4"));
        ClientResponse r = t.send("GET", "/v");
        assertEquals(200, r.status());
        assertEquals("video/mp4", r.header("Content-Type"));
        assertEquals("nosniff", r.header("X-Content-Type-Options"));
        assertArrayEquals(content(0, 300), r.body());
        assertNull(r.header("Content-Disposition"));
    }

    @Test
    public void IR_HTTP_016_AC4_downloadNamesAndTypesTheSourceLikeAFile() throws IOException { // IR-HTTP-016 AC-4
        String[][] expected = {{"report.pdf", "application/pdf"}, {"보고서.pdf", "application/pdf"},
            {"a\r\nSet-Cookie: x=1\".pdf", "application/pdf"}, {"notes.txt", "text/plain; charset=UTF-8"},
            {"x.cust", "text/x-custom; charset=UTF-8"}, {"x.nosuchtype", "application/octet-stream"},
            {"README", "application/octet-stream"}};
        File file = tmp.newFile("any.bin");
        for (String[] e : expected) {
            TestApp t = TestApp.create();
            t.app().mimeTypes().register("cust", "text/x-custom");
            t.app().get("/file", (req, res) -> res.download(file, e[0]));
            t.app().get("/source", (req, res) -> res.download(source(), e[0]));
            ClientResponse r = t.send("GET", "/source");
            assertEquals(e[0], 200, r.status());
            assertEquals(e[0], t.send("GET", "/file").header("Content-Disposition"), r.header("Content-Disposition"));
            assertEquals(e[0], e[1], r.header("Content-Type"));
            assertArrayEquals(e[0], content(0, 300), r.body());
        }
    }

    @Test
    public void IR_HTTP_016_AC5_nullAndInvalidArgumentsAreRefusedBeforeTheCommit() { // IR-HTTP-016 AC-5
        Class<?> npe = NullPointerException.class;
        assertEquals(npe, refusal(res -> res.file(null, "text/plain")).getClass());
        assertEquals(npe, refusal(res -> res.file(source(), null)).getClass());
        assertEquals(npe, refusal(res -> res.download((ContentSource) null, "a.txt")).getClass());
        assertEquals(npe, refusal(res -> res.download(source(), null)).getClass());
        for (String type : new String[] {"text/plain\r\nX-A: 1", "text/\u0001", "text/\uD55C"}) {
            RecordingSource s = source();
            assertEquals(type, IllegalArgumentException.class, refusal(res -> res.file(s, type)).getClass());
            assertEquals(type, Collections.emptyList(), s.bodyCalls());
        }
    }

    @Test
    public void IR_HTTP_016_AC6_coreNamesNoAndroidType() throws Exception { // IR-HTTP-016 AC-6
        for (java.lang.reflect.Method m : ContentSource.class.getDeclaredMethods()) {
            List<Class<?>> types = new ArrayList<>(Arrays.asList(m.getParameterTypes()));
            types.addAll(Arrays.asList(m.getExceptionTypes()));
            types.add(m.getReturnType());
            for (Class<?> type : types) {
                assertTrue(m.toString(), type.isPrimitive() || type.getName().matches("java\\.(io|lang)\\.\\w+"));
            }
        }
        for (String name : apiClassNames()) {
            String constants = new String(apiClass(name), StandardCharsets.ISO_8859_1);
            assertFalse(name, constants.contains("android/"));
        }
        List<Path> modules;
        try (Stream<Path> dirs = Files.list(new File("..").toPath())) {
            modules = dirs.filter(d -> d.getFileName().toString().startsWith("NaruServe")
                    && Files.isDirectory(d.resolve("src/main"))).collect(Collectors.toList());
        }
        assertTrue(modules.toString(), modules.size() > 5);
        for (Path module : modules) {
            List<Path> sources;
            try (Stream<Path> files = Files.walk(module.resolve("src/main"))) {
                sources = files.filter(f -> f.toString().matches(".*\\.(java|kt)")).collect(Collectors.toList());
            }
            for (Path f : sources) {
                String code = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                assertFalse(f.toString(), code.contains("ContentSource") && code.matches("(?s).*\\bandroidx?\\.[a-z].*"));
            }
        }
    }

    @Test
    public void IR_HTTP_016_AC9_newAndChangedClassesAreJava8Bytecode() throws Exception { // IR-HTTP-016 AC-9
        // The API 21 half is the animal-sniffer task, which every build of this module runs on its main classes.
        List<String> changed = apiClassNames().stream()
                .filter(n -> n.matches(".*/(ContentSource|Response|DefaultResponse|FileResponder)(\\$.*)?\\.class"))
                .collect(Collectors.toList());
        assertTrue(changed.toString(), changed.size() >= 4);
        for (String name : changed) {
            assertEquals(name, 52, TestSupport.classFileMajorVersion(name, new ByteArrayInputStream(apiClass(name))));
        }
    }

    private static JarFile apiJar() throws IOException {
        return new JarFile(System.getProperty("naruserve.apiJar"));
    }

    private static List<String> apiClassNames() throws IOException {
        List<String> names = new ArrayList<>();
        try (JarFile jar = apiJar()) {
            for (Enumeration<JarEntry> e = jar.entries(); e.hasMoreElements(); ) {
                String name = e.nextElement().getName();
                if (name.endsWith(".class")) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    private static byte[] apiClass(String name) throws IOException {
        try (JarFile jar = apiJar(); InputStream in = jar.getInputStream(jar.getJarEntry(name))) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) >= 0; ) {
                out.write(b, 0, n);
            }
            return out.toByteArray();
        }
    }
}
