package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.HttpException;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.NoLeftoverThreads;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import com.snoworca.tinyhttpd.http.ContentLengthExceededException;
import com.snoworca.tinyhttpd.http.MalformedBodyException;
import com.snoworca.tinyhttpd.http.TruncatedBodyException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

/** Request body exception mapping. SDS-AC-n cites docs/sds/2026-10-19.naruserve.naruserve-v1-wave-5-6.sds.md. */
// FR-APP-024 AC-3; CON-APP-010 AC-4/5: current common HTTP uses HTML final errors;
// the original status, input limits, slot bounds and upload cleanup assertions remain.
public class TinyHttpdBodyStreamTest {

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

    private static void assertMapped(int status, IOException original) throws IOException {
        HttpException e = TinyHttpdBodyStream.map(original);
        assertEquals(status, e.status());
        assertSame(original, e.getCause());
    }

    // SDS-AC-1; FR-ENGINE-005 AC-1
    @Test
    public void sdsAc1_FR_ENGINE_005_AC1_constructedBodyExceptionsMapToStatusesKeepingTheCause() throws IOException {
        assertMapped(413, new com.snoworca.tinyhttpd.http.BodyTooLargeException("too large"));
        assertMapped(408, new SocketTimeoutException("slow"));
        assertMapped(400, new TruncatedBodyException("short"));
        assertMapped(400, new MalformedBodyException("bad chunk"));
    }

    // SDS-AC-1; FR-ENGINE-005 AC-1
    @Test
    public void sdsAc1_FR_ENGINE_005_AC1_readAndSkipThrowTheMappedException() {
        InputStream failing = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new TruncatedBodyException("short");
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                throw new SocketTimeoutException("slow");
            }

            @Override
            public long skip(long n) throws IOException {
                throw new MalformedBodyException("bad");
            }
        };
        TinyHttpdBodyStream in = new TinyHttpdBodyStream(failing);
        assertEquals(400, statusOf(() -> in.read()));
        assertEquals(408, statusOf(() -> in.read(new byte[4], 0, 4)));
        assertEquals(400, statusOf(() -> in.skip(3)));
    }

    // SDS-AC-1; FR-ENGINE-005 AC-1
    @Test(timeout = 20000)
    public void sdsAc1_FR_ENGINE_005_AC1_truncatedBodyOverTheSocketGives400() throws Exception {
        app = Http.app(new TinyHttpdAdapter(), new RecordingLogger());
        app.errorDetails(true); // SEC-APP-031: the page names the cause of the 400
        app.post("/json", (req, res) -> {
            req.body(Object.class);
            res.send("read");
        });
        int port = app.listen(0).port();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            s.setSoTimeout(10000);
            OutputStream out = s.getOutputStream();
            // Whitespace only, so the fixture codec is never reached; 3 of the declared 50 bytes, then EOF.
            out.write(("POST /json HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"
                    + "Content-Length: 50\r\n\r\n   ").getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            s.shutdownOutput();
            String response = Http.readAll(s.getInputStream());
            assertEquals(response, 400, Http.status(response));
            CrossAdapterTest.htmlError(response, "TruncatedBodyException");
        }
    }

    // SDS-AC-2; FR-ENGINE-005 AC-1
    @Test
    public void sdsAc2_FR_ENGINE_005_AC1_responseSideOverrunIsNotMapped() {
        ContentLengthExceededException overrun = new ContentLengthExceededException("wrote past length");
        try {
            TinyHttpdBodyStream.map(overrun);
            fail("ContentLengthExceededException must not become a client status");
        } catch (IOException e) {
            assertSame(overrun, e);
        }
    }

    // FR-ENGINE-013 AC-4: the module's sources, main and test, name TinyHttpd's BodyTooLargeException only by its fully
    // qualified name so it cannot be confused with the public com.snoworca.naruserve.BodyTooLargeException
    @Test
    public void FR_ENGINE_013_AC4_moduleSourcesNameTinyHttpdsBodyTooLargeExceptionOnlyByFullyQualifiedName()
            throws IOException {
        String fqn = "com.snoworca.tinyhttpd.http.BodyTooLargeException";
        List<String> offenders = new ArrayList<>();
        for (String dir : new String[] {"src/main/java", "src/test/java"}) {
            File root = new File(dir);
            assertTrue(root.getAbsolutePath(), root.isDirectory());
            List<File> sources = new ArrayList<>();
            collectJava(root, sources);
            assertFalse(root.getAbsolutePath(), sources.isEmpty());
            for (File f : sources) {
                for (String line : read(f).split("\\r?\\n")) {
                    String t = line.trim();
                    if (t.equals("import " + fqn + ";") || t.equals("import com.snoworca.tinyhttpd.http.*;")) {
                        offenders.add(f.getPath() + ": " + t);
                    }
                }
            }
        }
        assertEquals("single-type or on-demand imports of TinyHttpd's BodyTooLargeException package",
                new ArrayList<String>(), offenders);
        File adapterStream = new File("src/main/java/com/snoworca/naruserve/tinyhttpd/TinyHttpdBodyStream.java");
        assertTrue("TinyHttpdBodyStream names " + fqn, read(adapterStream).contains("instanceof " + fqn));
    }

    // FR-ENGINE-013 AC-4; FR-ENGINE-005 AC-1: a constructed TinyHttpd BodyTooLargeException still maps to HttpException
    // 413 with the original as cause, while NaruServe's own public BodyTooLargeException is not this mapping's input
    @Test
    public void FR_ENGINE_013_AC4_tinyHttpdBodyTooLargeExceptionMapsTo413KeepingTheCause() throws IOException {
        com.snoworca.tinyhttpd.http.BodyTooLargeException original =
                new com.snoworca.tinyhttpd.http.BodyTooLargeException("too large");
        HttpException mapped = TinyHttpdBodyStream.map(original);
        assertEquals(413, mapped.status());
        assertSame(original, mapped.getCause());

        com.snoworca.naruserve.BodyTooLargeException own = new com.snoworca.naruserve.BodyTooLargeException(1024);
        try {
            TinyHttpdBodyStream.map(own);
            fail("NaruServe's BodyTooLargeException is not a TinyHttpd body error of the adapter");
        } catch (IOException e) {
            assertSame(own, e);
        }
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static void collectJava(File dir, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File c : children) {
            if (c.isDirectory()) {
                collectJava(c, out);
            } else if (c.getName().endsWith(".java")) {
                out.add(c);
            }
        }
    }

    private interface Read {
        long run() throws IOException;
    }

    private static int statusOf(Read r) {
        try {
            r.run();
        } catch (HttpException e) {
            return e.status();
        } catch (IOException e) {
            throw new AssertionError("unmapped " + e, e);
        }
        throw new AssertionError("no exception");
    }
}
