package com.snoworca.naruserve;

import static com.snoworca.naruserve.StaticTraversalTest.write;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** StaticOptions.untrustedContent (SEC-STATIC-002). */
public class StaticUntrustedTest {

    private static final String CSP = "Content-Security-Policy";
    private static final String[] PAGES = {"a.html", "a.svg", "a.xml", "a.js", "a.pdf", "a.unknown", "a.data"};
    private static final String[] INLINE = {"a.txt", "a.png", "a.mp3", "a.mp4"};

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Before
    public void files() throws IOException {
        for (String[] names : new String[][] {PAGES, INLINE}) {
            for (String name : names) {
                write(new File(tmp.getRoot(), name), "content");
            }
        }
    }

    private TestApp app(boolean untrusted) {
        TestApp t = TestApp.create();
        t.app().staticFiles("/u", tmp.getRoot(), o -> o.untrustedContent(untrusted).mime("data", "text/html"));
        return t;
    }

    private static List<String> policies(ClientResponse r) {
        List<String> values = new ArrayList<>();
        for (Map.Entry<String, String> h : r.headers()) {
            if (h.getKey().equalsIgnoreCase(CSP)) {
                values.add(h.getValue());
            }
        }
        return values;
    }

    // SEC-STATIC-002 AC-1 AC-2
    @Test
    public void ac1_pagesAreAttachmentsAndEveryFileIsSandboxed() {
        TestApp t = app(true);
        for (String[] names : new String[][] {PAGES, INLINE}) {
            for (String name : names) {
                ClientResponse r = t.send("GET", "/u/" + name);
                assertEquals(name, 200, r.status());
                assertEquals(name, "content", r.text());
                String disposition = names == PAGES ? "attachment; filename=\"" + name + "\"" : null;
                for (ClientResponse answer : new ClientResponse[] {r, t.send("HEAD", "/u/" + name),
                        t.send("GET", "/u/" + name, "Range", "bytes=0-1")}) {
                    assertEquals(name, disposition, answer.header("Content-Disposition"));
                    assertEquals(name, "sandbox", answer.header(CSP));
                    assertEquals(name, "nosniff", answer.header("X-Content-Type-Options"));
                }
                ClientResponse fresh = t.send("GET", "/u/" + name, "If-None-Match", "*");
                assertEquals(name, 304, fresh.status());
                assertEquals(name, "sandbox", fresh.header(CSP));
            }
        }
    }

    // SEC-STATIC-002 AC-3
    @Test
    public void ac3_aPolicyOfTheAppStays() {
        TestApp t = TestApp.create();
        t.app().use((req, res, next) -> {
            res.header(CSP, "default-src 'self'");
            next.run();
        });
        t.app().staticFiles("/u", tmp.getRoot(), o -> o.untrustedContent(true));
        assertEquals(Arrays.asList("default-src 'self'", "sandbox"), policies(t.send("GET", "/u/a.html")));
    }

    // SEC-STATIC-002 AC-3
    @Test
    public void ac3_aFailedPreconditionIsNoAttachment() {
        ClientResponse r = app(true).send("GET", "/u/a.html", "If-Match", "\"other\"");
        assertEquals(412, r.status());
        assertNull(r.header("Content-Disposition"));
    }

    // SEC-STATIC-002 AC-4
    @Test
    public void ac4_nothingChangesWithoutTheOption() {
        TestApp plain = TestApp.create();
        plain.app().staticFiles("/u", tmp.getRoot());
        for (TestApp t : new TestApp[] {app(false), plain}) {
            for (String name : PAGES) {
                ClientResponse r = t.send("GET", "/u/" + name);
                assertNull(name, r.header("Content-Disposition"));
                assertEquals(name, Collections.emptyList(), policies(r));
            }
        }
    }
}
