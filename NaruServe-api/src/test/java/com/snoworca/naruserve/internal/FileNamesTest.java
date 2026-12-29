package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.snoworca.naruserve.testing.TestApp;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A file is served only under the exact spelling of its name (SEC-STATIC-001). */
public class FileNamesTest {

    private static final File DIR = new File("/share");

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    /** One directory of a simulated file system; {@code canonical} repeats the spelling it is asked about. */
    private static class Directory extends FileNames {
        private final List<String> entries;
        private final boolean folding;
        int listings;

        Directory(boolean folding, String... entries) {
            this.folding = folding;
            this.entries = Arrays.asList(entries);
        }

        private String key(String name) {
            String plain = name.replace("\u200d", "");
            return folding ? Normalizer.normalize(plain.toUpperCase(Locale.ROOT), Normalizer.Form.NFD) : name;
        }

        @Override
        String canonical(File f) {
            return f.getPath();
        }

        @Override
        boolean exists(File f) {
            for (String entry : entries) {
                if (key(entry).equals(key(f.getName()))) {
                    return true;
                }
            }
            return false;
        }

        @Override
        String[] list(File dir) {
            listings++;
            return entries.toArray(new String[0]);
        }

        boolean exact(String name) throws IOException {
            assertTrue("the file system opens " + name, exists(new File(DIR, name)));
            return exact(DIR.getPath(), name, new File(DIR, name).getPath());
        }
    }

    private static String nfd(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD);
    }

    // SEC-STATIC-001 AC-2
    @Test
    public void ac2_otherSpellingsAreRefusedWhereThePlatformRepeatsThem() throws IOException {
        Directory share = new Directory(true, "secret.txt", "\uBE44\uBC00", "caf\u00e9", "2024", "\uAC00");
        for (String name : new String[] {"secret.txt", "\uBE44\uBC00", "caf\u00e9", "2024", "\uAC00"}) {
            assertTrue(name, share.exact(name));
        }
        for (String name : new String[] {"SECRET.txt", "Secret.txt", "\u017Fecret.txt", nfd("\uBE44\uBC00"),
                nfd("caf\u00e9"), "CAF\u00c9", "2024\u200d", "secret\u200d.txt"}) {
            assertFalse(name, share.exact(name));
        }
    }

    // SEC-STATIC-001 AC-3
    @Test
    public void ac3_namesThatDifferOnlyInCaseAreBothAcceptedWhereTheyAreKeptApart() throws IOException {
        Directory share = new Directory(false, "a.txt", "A.TXT", "only.txt", "2024");
        assertTrue(share.exact("a.txt"));
        assertTrue(share.exact("A.TXT"));
        share.listings = 0;
        assertTrue(share.exact("only.txt"));
        assertTrue(share.exact("2024"));
        assertEquals(0, share.listings);
    }

    // SEC-STATIC-001 AC-4
    @Test
    public void ac4_anUnlistableDirectoryRefusesOnlyAnUnsettledName() throws IOException {
        for (boolean folding : new boolean[] {false, true}) {
            Directory share = new Directory(folding, "only.txt", "2024") {
                @Override
                String[] list(File dir) {
                    return null;
                }
            };
            assertEquals(!folding, share.exact("only.txt"));
            assertTrue(share.exact("2024"));
        }
    }

    private static void write(File f, String text) throws IOException {
        f.getParentFile().mkdirs();
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    // SEC-STATIC-001 AC-1
    @Test
    public void ac1_anotherLetterCaseIs404OnACaseInsensitiveFileSystem() throws IOException {
        File root = tmp.getRoot();
        write(new File(root, "private/secret.txt"), "SECRET");
        write(new File(root, "private/index.html"), "INDEX");
        assumeTrue("case-insensitive file system", new File(root, "PRIVATE").exists());
        for (boolean allow : new boolean[] {false, true}) {
            if (allow) {
                Files.createSymbolicLink(new File(root, "link").toPath(), new File(root, "private").toPath());
            }
            TestApp t = TestApp.create();
            t.app().get("/one", (req, res) -> res.file(new File(root, "private/secret.txt")));
            t.app().get("/other", (req, res) -> res.file(new File(root, "private/SECRET.txt")));
            t.app().staticFiles("/", root, o -> o.allowSymlinks(allow).directoryListing(true));
            assertEquals("SECRET", t.send("GET", "/private/secret.txt").text());
            assertEquals("INDEX", t.send("GET", "/private/").text());
            assertEquals(301, t.send("GET", "/private").status());
            assertEquals("SECRET", t.send("GET", "/one").text());
            for (String path : new String[] {"/PRIVATE/secret.txt", "/private/SECRET.txt", "/private/%C5%BFecret.txt",
                    "/PRIVATE/", "/PRIVATE", "/other"}) {
                assertEquals(allow + " " + path, 404, t.send("GET", path).status());
            }
            if (allow) {
                assertEquals("SECRET", t.send("GET", "/link/secret.txt").text());
                assertEquals(404, t.send("GET", "/LINK/secret.txt").status());
                assertEquals(404, t.send("GET", "/link/SECRET.txt").status());
            }
        }
    }
}
