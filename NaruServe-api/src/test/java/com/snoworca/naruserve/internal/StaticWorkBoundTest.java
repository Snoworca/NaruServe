package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.CachePolicy;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.TestApp;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A missing static path costs a fixed amount of work and stack (FR-STATIC-015). */
public class StaticWorkBoundTest {

    private static final CachePolicy POLICY = CachePolicy.noCache();

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static String segments(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append(i == 0 ? "" : "/").append('a');
        }
        return b.toString();
    }

    // FR-STATIC-015 AC-1
    @Test
    public void ac1_missingDeepPathComputesNoCanonicalForm() throws Exception {
        AtomicInteger canonical = new AtomicInteger();
        FileNames counting = new FileNames() {
            @Override
            String canonical(File f) throws IOException {
                canonical.incrementAndGet();
                return super.canonical(f);
            }
        };
        File root = tmp.getRoot().getCanonicalFile();
        for (boolean allowSymlinks : new boolean[] {false, true}) {
            FileResourceResolver r = new FileResourceResolver(root, allowSymlinks, counting);
            String path = segments(400);
            try {
                r.stat(path);
                fail("missing path read");
            } catch (FileNotFoundException expected) {
                // missing
            }
            assertEquals(false, r.reachable(new File(root, path)));
            assertEquals(0, canonical.get());
        }
        TestApp t = TestApp.create();
        t.app().staticFiles("/", root);
        assertEquals(404, t.send("GET", "/" + segments(400)).status());
    }

    // FR-STATIC-015 AC-2
    @Test
    public void ac2_overlongPathIs404WithoutErrorLine() {
        RecordingLogger log = new RecordingLogger();
        TestApp t = TestApp.create();
        t.app().logger(log);
        t.app().get("/file", (req, res) -> res.file(new File(tmp.getRoot(), segments(4000) + "/x.txt")));
        t.app().staticFiles("/", tmp.getRoot(), o -> o.cache("*.css", POLICY).spaFallback(true));
        String name = new String(new char[2000]).replace('\0', 'n');
        for (String path : new String[] {"/" + name, "/" + segments(4000), "/" + segments(4000) + "/", "/file"}) {
            ClientResponse r = t.send("GET", path);
            assertEquals(path.length() + " characters", 404, r.status());
        }
        assertEquals(404, t.send("DELETE", "/" + segments(4000)).status());
        for (String line : log.lines) {
            assertTrue(line, !line.startsWith("ERROR"));
        }
    }

    private static List<Map.Entry<String, CachePolicy>> of(String pattern) {
        return Collections.<Map.Entry<String, CachePolicy>>singletonList(new SimpleImmutableEntry<>(pattern, POLICY));
    }

    // FR-STATIC-015 AC-3
    @Test
    public void ac3_patternsMatchLongPathsOnASmallStack() throws Exception {
        String deep = "/" + segments(4000);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread small = new Thread(null, () -> {
            try {
                assertSame(POLICY, CachePattern.select(of("*.css"), deep + "/b.css"));
                assertNull(CachePattern.select(of("*.css"), deep));
                assertSame(POLICY, CachePattern.select(of("**/a/**/b"), deep + "/b"));
                assertNull(CachePattern.select(of("/x/**"), deep));
                assertSame(POLICY, CachePattern.select(of("/x/**"), "/x" + deep));
            } catch (Throwable t) {
                failure.set(t);
            }
        }, "small-stack", 256 * 1024);
        small.start();
        small.join();
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    /** The meaning of a pattern as the regular expression that first defined it. */
    private static Pattern reference(String pattern) {
        String p = pattern.startsWith("/") ? pattern : pattern.startsWith("**/") ? "/" + pattern : "/**/" + pattern;
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < p.length();) {
            if (p.startsWith("**/", i)) {
                re.append("(?:[^/]*/)*");
                i += 3;
            } else if (p.startsWith("**", i)) {
                re.append(".*");
                i += 2;
            } else {
                re.append(p.charAt(i) == '*' ? "[^/]*" : Pattern.quote(p.substring(i, i + 1)));
                i++;
            }
        }
        return Pattern.compile(re.toString());
    }

    // FR-STATIC-015 AC-4; FR-STATIC-008 AC-4
    @Test
    public void ac4_everyPatternKeepsItsMeaning() {
        String[] patterns = {"*.css", "/assets/**", "**/*.html", "/a*.txt", "/a+b.txt", "**", "*", "/", "/a/*", "/a/**/b",
                "**/a/**/b", "/a**/b", "/a/**b", "/***/b", "*a*b*", "/**/", "", "/a/*/b/**/c*"};
        String[] atoms = {"a", "b", "/", ".css", "c"};
        Map<String, Pattern> references = new HashMap<>();
        for (String p : patterns) {
            references.put(p, reference(p));
        }
        for (int code = 0; code < 5 * 5 * 5 * 5 * 5 * 5; code++) {
            StringBuilder path = new StringBuilder("/");
            for (int c = code; c > 0; c /= 5) {
                path.append(atoms[c % 5]);
            }
            for (String p : patterns) {
                boolean expected = references.get(p).matcher(path).matches();
                assertEquals(p + " on " + path, expected, CachePattern.select(of(p), path.toString()) != null);
            }
        }
    }
}
