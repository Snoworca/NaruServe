package com.snoworca.naruserve;

import static com.snoworca.naruserve.StaticConditionalTest.ETAG;
import static com.snoworca.naruserve.StaticConditionalTest.bytes;
import static com.snoworca.naruserve.StaticTraversalTest.write;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** res.fileFrom and res.downloadFrom (IR-STATIC-003). */
public class FileFromTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private File root;

    @Before
    public void tree() throws IOException {
        root = new File(tmp.getRoot(), "root");
        write(new File(tmp.getRoot(), "outside.txt"), "OUTSIDE");
        write(new File(root, ".hidden"), "HIDDEN");
        bytes(new File(root, "docs/a.txt"), 1234);
        Files.createSymbolicLink(new File(root, "link.txt").toPath(), new File(root, "docs/a.txt").toPath());
    }

    // IR-STATIC-003 AC-1
    @Test
    public void ac1_theFileIsAnsweredLikeResFile() {
        TestApp t = TestApp.create();
        t.app().get("/file", (req, res) -> res.fileFrom(root, "docs/a.txt"));
        t.app().get("/download", (req, res) -> res.downloadFrom(root, "docs/a.txt", "r\r\n1.txt"));
        for (String p : new String[] {"/file", "/download"}) {
            ClientResponse r = t.send("GET", p);
            assertEquals(p, 200, r.status());
            assertEquals(p, 1234, r.body().length);
            assertEquals(p, "text/plain; charset=UTF-8", r.header("Content-Type"));
            assertEquals(p, ETAG, r.header("ETag"));
            assertEquals(p, 304, t.send("GET", p, "If-None-Match", ETAG).status());
            assertEquals(p, "bytes 0-9/1234", t.send("GET", p, "Range", "bytes=0-9").header("Content-Range"));
        }
        assertNull(t.send("GET", "/file").header("Content-Disposition"));
        assertEquals("attachment; filename=\"r1.txt\"", t.send("GET", "/download").header("Content-Disposition"));
    }

    // IR-STATIC-003 AC-2
    @Test
    public void ac2_everythingOutsideTheRulesIsAMissingFile() {
        String absolute = new File(root, "docs/a.txt").getAbsolutePath();
        for (String path : new String[] {"../outside.txt", "docs/../../outside.txt", "docs/../docs/a.txt", ".", "..",
                "./docs/a.txt", "docs\\a.txt", "docs/a.txt\0", absolute, "docs/a.txt/", "docs//a.txt", "", "/",
                ".hidden", "%2e%2e/outside.txt", "..%2foutside.txt", "docs%2Fa.txt", "a%00", "docs", "missing.txt",
                "link.txt"}) {
            TestApp t = TestApp.create();
            t.app().get("/file", (req, res) -> res.fileFrom(root, path));
            t.app().get("/download", (req, res) -> res.downloadFrom(root, path, "a.txt"));
            for (String p : new String[] {"/file", "/download"}) {
                ClientResponse r = t.send("GET", p);
                assertEquals(p + " " + path, 404, r.status());
                assertNull(p + " " + path, r.header("Content-Disposition"));
            }
        }
    }

    // IR-STATIC-003 AC-2
    @Test
    public void ac2_requestValuesStayBelowTheRoot() {
        TestApp t = TestApp.create();
        t.app().get("/param/:name", (req, res) -> res.fileFrom(root, req.param("name")));
        t.app().get("/query", (req, res) -> res.fileFrom(root, req.query("name")));
        assertEquals(200, t.send("GET", "/param/docs%2Fa.txt").status());
        assertEquals(200, t.send("GET", "/query?name=docs%2Fa.txt").status());
        for (String name : new String[] {"..%2Foutside.txt", "%2e%2e%2foutside.txt", "%252e%252e%252foutside.txt",
                "docs%2F..%2F..%2Foutside.txt", "%2Fetc%2Fhosts", "link.txt"}) {
            for (String target : new String[] {"/param/" + name, "/query?name=" + name}) {
                ClientResponse r = t.send("GET", target);
                assertEquals(target, 404, r.status());
                assertFalse(target, r.text().contains("OUTSIDE"));
            }
        }
    }

    // IR-STATIC-003 AC-3
    @Test
    public void ac3_nullArgumentsAndCommittedResponsesThrow() {
        TestApp t = TestApp.create();
        AtomicReference<Throwable> late = new AtomicReference<>();
        t.app().get("/null", (req, res) -> {
            nullPointer(() -> res.fileFrom(null, "a"));
            nullPointer(() -> res.fileFrom(root, null));
            nullPointer(() -> res.downloadFrom(null, "a", "a"));
            nullPointer(() -> res.downloadFrom(root, null, "a"));
            nullPointer(() -> res.downloadFrom(root, "a", null));
            res.send("checked");
            try {
                res.fileFrom(root, "docs/a.txt");
            } catch (IllegalStateException expected) {
                late.set(expected);
            }
        });
        assertEquals("checked", t.send("GET", "/null").text());
        assertTrue(late.get() instanceof IllegalStateException);
    }

    private static void nullPointer(Runnable call) {
        try {
            call.run();
        } catch (NullPointerException expected) {
            return;
        }
        fail("null accepted");
    }
}
