package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.ConsoleLogger;
import com.snoworca.naruserve.HttpException;
import com.snoworca.naruserve.RouteHandler;
import com.snoworca.naruserve.UploadFile;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.StubJsonCodec;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * What a failed upload or a failed save leaves on disk (FR-MULTIPART-007). A full disk is simulated by the stream
 * that {@link SpoolRegistry} opens, never by filling a disk.
 */
public class MultipartFailureCleanupTest {

    private static final String B = "fail";

    /** The step of writing a file that fails. */
    private enum Step { OPEN, WRITE, CLOSE }

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    /** Every file opened for writing, in order: temp files and save destinations. */
    private final List<File> opened = new CopyOnWriteArrayList<>();
    private final List<Object> seen = new CopyOnWriteArrayList<>();
    /** Files whose stream is still open. */
    private final List<File> unclosed = new CopyOnWriteArrayList<>();
    private final List<File> deletedBeforeClose = new CopyOnWriteArrayList<>();
    private File dir;

    @Before
    public void makeSpoolDirectory() throws IOException {
        dir = tmp.newFolder("spool");
    }

    /** Windows refuses to delete a file that is still open, so a failure closes the stream first. */
    @After
    public void everyStreamWasClosedBeforeItsFileWasDeleted() {
        assertEquals(Collections.emptyList(), unclosed);
        assertEquals(Collections.emptyList(), deletedBeforeClose);
    }

    /** One file part per size, named f0, f1, …, each filled with its own letter. */
    private static byte[] body(int... sizes) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < sizes.length; i++) {
            char[] content = new char[sizes[i]];
            Arrays.fill(content, (char) ('a' + i));
            b.append("--" + B + "\r\nContent-Disposition: form-data; name=\"f").append(i)
                    .append("\"; filename=\"a.bin\"\r\n\r\n").append(content).append("\r\n");
        }
        return b.append("--" + B + "--\r\n").toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Writes to a real file, but {@code step} of the {@code nth} file opened (from 1) fails with {@code failure}. */
    private SpoolRegistry.Opener failing(int nth, Step step, IOException failure) {
        return f -> {
            opened.add(f);
            boolean fails = opened.size() == nth;
            if (fails && step == Step.OPEN) {
                throw failure;
            }
            OutputStream file = new FileOutputStream(f);
            unclosed.add(f);
            return new FilterOutputStream(file) {
                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    if (fails && step == Step.WRITE) {
                        out.write(b, off, len / 2); // a full disk takes a part of the bytes first
                        throw failure;
                    }
                    out.write(b, off, len);
                }

                @Override
                public void close() throws IOException {
                    if (unclosed.remove(f) && !f.exists()) {
                        deletedBeforeClose.add(f);
                    }
                    out.close();
                    if (fails && step == Step.CLOSE) {
                        throw failure;
                    }
                }
            };
        };
    }

    private SpoolRegistry.Opener recording() {
        return failing(0, Step.OPEN, new IOException("unused"));
    }

    /**
     * Posts {@code body} to {@code handler} and checks that the end of the request left no temp file;
     * {@code contentLength} -1 sends none, as a chunked request.
     */
    private int post(MultipartSettings s, SpoolRegistry.Opener opener, byte[] body, long contentLength,
            RouteHandler handler) {
        InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
        DefaultRestApp app = new DefaultRestApp(adapter, new StubJsonCodec(), new ConsoleLogger());
        app.multipart(o -> o.maxFileSize(s.maxFileSize()).maxRequestSize(s.maxRequestSize())
                .memoryThreshold(s.memoryThreshold()).tempDirectory(dir));
        app.spool().opener(opener);
        app.post("/up", handler);
        app.listen(0);
        try {
            ClientRequest r = ClientRequest.of("POST", "/up")
                    .header("Content-Type", "multipart/form-data; boundary=" + B).body(body);
            if (contentLength >= 0) {
                r.header("Content-Length", String.valueOf(contentLength));
            }
            int status = adapter.send(r).status();
            assertNoTempFile(); // before the shutdown, which deletes every temp file of the app itself
            return status;
        } finally {
            app.shutdown(5, TimeUnit.SECONDS);
        }
    }

    private RouteHandler readsParts() {
        return (req, res) -> {
            seen.add(req.parts().size());
            res.send("ok");
        };
    }

    private MultipartSettings spoolingSettings() {
        MultipartSettings s = new MultipartSettings();
        s.memoryThreshold(16).tempDirectory(dir);
        return s;
    }

    private void assertNoTempFile() {
        assertEquals(Collections.emptyList(), Arrays.asList(dir.list()));
    }

    // FR-MULTIPART-007 AC-3: the second part is one byte over maxFileSize, the first one was spooled already
    @Test
    public void FR_MULTIPART_007_AC3_partOverMaxFileSizeDeletesEveryTempFile() {
        MultipartSettings s = spoolingSettings();
        s.maxFileSize(1024);
        byte[] fits = body(500, 1024);
        assertEquals(200, post(s, recording(), fits, fits.length, readsParts()));
        assertEquals(Arrays.<Object>asList(2), seen);

        opened.clear();
        seen.clear();
        byte[] over = body(500, 1025);
        assertEquals(413, post(s, recording(), over, over.length, readsParts()));
        assertEquals("the first part was spooled", 1, opened.size());
        assertEquals(Collections.emptyList(), seen);
    }

    // FR-MULTIPART-007 AC-3: the body arrives in small pieces, so the refused part is on disk too when its limit is passed
    @Test
    public void FR_MULTIPART_007_AC3_partOverMaxFileSizeIsDeletedWhenItWasSpooledItself() throws IOException {
        MultipartSettings s = spoolingSettings();
        s.maxFileSize(1024);
        SpoolRegistry spool = new SpoolRegistry();
        spool.opener(recording());
        InputStream pieces = new ByteArrayInputStream(body(500, 1025)) {
            @Override
            public synchronized int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(len, 100));
            }
        };
        try {
            MultipartParser.parse(pieces, B, s, 1024, spool);
            fail("parsed a part over maxFileSize");
        } catch (HttpException e) {
            assertEquals(413, e.status());
        }
        assertEquals("both parts were spooled", 2, opened.size());
        assertNoTempFile();
    }

    // FR-MULTIPART-007 AC-4: no declared length, so the limit is passed while the second part is being spooled
    @Test
    public void FR_MULTIPART_007_AC4_chunkedBodyOverMaxRequestSizeDeletesEveryTempFile() {
        MultipartSettings s = spoolingSettings();
        s.maxRequestSize(20000);
        assertEquals(413, post(s, recording(), body(500, 30000), -1, readsParts()));
        assertEquals("both parts were spooled", 2, opened.size());
        assertEquals(Collections.emptyList(), seen);
    }

    // FR-MULTIPART-007 AC-5, CON-BUILD-023 AC-4: maxRequestSize 5368709120 accepts that declared length, one more is 413
    @Test
    public void FR_MULTIPART_007_AC5_declaredLengthOverMaxRequestSizeCreatesNoTempFile() {
        MultipartSettings s = spoolingSettings();
        s.maxFileSize(5368709120L).maxRequestSize(5368709120L);
        assertEquals(413, post(s, recording(), body(500), 5368709121L, readsParts()));
        assertEquals(Collections.emptyList(), opened);
        assertEquals(Collections.emptyList(), seen);

        assertEquals(200, post(s, recording(), body(500), 5368709120L, readsParts()));
        assertEquals(Arrays.<Object>asList(1), seen);
    }

    // FR-MULTIPART-007 AC-6: opening, writing or closing the second temp file fails
    @Test
    public void FR_MULTIPART_007_AC6_spoolFailureAnswers500AndDeletesEveryTempFile() {
        for (Step step : Step.values()) {
            for (int size : new int[] {500, 30000}) { // the failing write is the flushed buffer, or a later one
                opened.clear();
                seen.clear();
                IOException full = new IOException("No space left on device");
                byte[] b = body(size, size);
                assertEquals(step.name(), 500, post(spoolingSettings(), failing(2, step, full), b, b.length, (req, res) -> {
                    try {
                        req.parts();
                    } catch (HttpException e) {
                        seen.add(e.status());
                        seen.add(e.getCause());
                        seen.add(dir.list().length); // deleted when the accessor throws, not only at request end
                        throw e;
                    }
                }));
                assertEquals(step.name(), Arrays.<Object>asList(500, full, 0), seen);
                assertEquals(step.name(), 2, opened.size());
            }
        }
    }

    // FR-MULTIPART-007 AC-6: the handler may answer the failure itself
    @Test
    public void FR_MULTIPART_007_AC6_handlerMayAnswerASpoolFailureItself() {
        byte[] b = body(500);
        assertEquals(507, post(spoolingSettings(), failing(1, Step.WRITE, new IOException("full")), b, b.length,
                (req, res) -> {
                    try {
                        req.file("f0");
                    } catch (HttpException e) {
                        res.status(507).send("disk full");
                    }
                }));
    }

    // FR-MULTIPART-007 AC-6: no temp file can be created for the second part, the one of the first part is deleted
    @Test
    public void FR_MULTIPART_007_AC6_createFailureDeletesTheTempFilesOfEarlierParts() throws IOException {
        MultipartSettings s = spoolingSettings();
        SpoolRegistry spool = new SpoolRegistry();
        spool.opener(f -> {
            opened.add(f);
            s.tempDirectory(new File(dir, "missing"));
            return new FileOutputStream(f);
        });
        try {
            MultipartParser.parse(new ByteArrayInputStream(body(500, 500)), B, s, 1024, spool);
            fail("parsed without a temp directory");
        } catch (HttpException e) {
            assertEquals(500, e.status());
            assertTrue(String.valueOf(e.getCause()), e.getCause() instanceof IOException);
        }
        assertEquals(1, opened.size());
        assertNoTempFile();
    }

    /** A 30000-byte part, spooled or in memory, of a registry that opens files with {@code opener} afterwards. */
    private DefaultUploadFile part(boolean spooled, SpoolRegistry.Opener opener) throws IOException {
        MultipartSettings s = spoolingSettings();
        s.memoryThreshold(spooled ? 16 : 65536);
        SpoolRegistry spool = new SpoolRegistry();
        DefaultUploadFile f = MultipartParser.parse(new ByteArrayInputStream(body(30000)), B, s, 1024, spool).get(0);
        assertEquals(spooled ? 1 : 0, dir.list().length);
        spool.opener(opener);
        return f;
    }

    private static void assertSaveThrows(IOException expected, UploadFile f, File dest) {
        try {
            f.save(dest);
            fail("save did not fail");
        } catch (IOException e) {
            assertSame(expected, e);
        }
    }

    // FR-MULTIPART-007 AC-7: a destination that save created is deleted; a failing close is a failed copy too
    @Test
    public void FR_MULTIPART_007_AC7_failedSaveDeletesTheDestinationItCreated() throws IOException {
        for (Step step : Step.values()) {
            for (boolean spooled : new boolean[] {true, false}) {
                opened.clear();
                IOException full = new IOException("No space left on device");
                File dest = new File(tmp.getRoot(), "new.bin");
                DefaultUploadFile f = part(spooled, failing(1, step, full));
                assertSaveThrows(full, f, dest);
                assertEquals(Arrays.asList(dest), opened);
                assertFalse(step + ": the partial copy is gone", dest.exists());
                f.release();
            }
        }
    }

    // FR-MULTIPART-007 AC-7: the write failure reaches the caller, not the one of the close after it
    @Test
    public void FR_MULTIPART_007_AC7_failingCloseDoesNotHideTheWriteFailure() throws IOException {
        IOException write = new IOException("write");
        File dest = new File(tmp.getRoot(), "new.bin");
        DefaultUploadFile f = part(true, d -> new FilterOutputStream(new FileOutputStream(d)) {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                throw write;
            }

            @Override
            public void close() throws IOException {
                out.close();
                throw new IOException("close");
            }
        });
        assertSaveThrows(write, f, dest);
        assertFalse(dest.exists());
        f.release();
    }

    // FR-MULTIPART-007 AC-7: the request ends (disconnect, shutdown) in the middle of the copy
    @Test
    public void FR_MULTIPART_007_AC7_releaseDuringSaveLeavesNoPartialCopy() throws IOException {
        File dest = new File(tmp.getRoot(), "new.bin");
        DefaultUploadFile[] f = new DefaultUploadFile[1];
        f[0] = part(true, d -> new FilterOutputStream(new FileOutputStream(d)) {
            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                out.write(b, off, len);
                f[0].release();
            }
        });
        try {
            f[0].save(dest);
            fail("save went on after the request ended");
        } catch (IOException expected) {
            // the content stream was closed
        }
        assertFalse(dest.exists());
        assertNoTempFile();
    }

    // FR-MULTIPART-007 AC-8: an existing destination keeps the bytes the copy wrote before it failed
    @Test
    public void FR_MULTIPART_007_AC8_failedSaveLeavesAnExistingDestination() throws IOException {
        for (Step step : Step.values()) {
            opened.clear();
            IOException full = new IOException("No space left on device");
            File dest = tmp.newFile("existing-" + step);
            Files.write(dest.toPath(), new byte[] {1, 2, 3});
            DefaultUploadFile f = part(true, failing(1, step, full));
            assertSaveThrows(full, f, dest);
            byte[] left = Files.readAllBytes(dest.toPath());
            if (step == Step.OPEN) {
                assertArrayEquals("never truncated", new byte[] {1, 2, 3}, left);
            } else {
                assertEquals(step.name(), step == Step.WRITE ? 4096 : 30000, left.length);
                assertEquals(step.name(), 'a', left[0]);
            }
            f.release();
        }
    }

    // FR-MULTIPART-007 AC-8: an empty file, an empty directory and a link to a file are existing destinations as well
    @Test
    public void FR_MULTIPART_007_AC8_failedSaveKeepsAnEmptyDestinationAndALink() throws IOException {
        IOException full = new IOException("No space left on device");
        File empty = tmp.newFile("empty.bin");
        File target = tmp.newFile("target.bin");
        File link = link("link.bin", target);
        for (File dest : new File[] {empty, link}) {
            opened.clear();
            DefaultUploadFile f = part(true, failing(1, Step.WRITE, full));
            assertSaveThrows(full, f, dest);
            assertEquals(dest.getName(), 4096, dest.length());
            f.release();
        }
        assertTrue(Files.isSymbolicLink(link.toPath()));
        assertEquals(4096, target.length());

        File directory = tmp.newFolder("directory");
        DefaultUploadFile f = part(true, FileOutputStream::new);
        try {
            f.save(directory);
            fail("saved to a directory");
        } catch (IOException expected) {
            assertTrue(directory.isDirectory());
        }
        f.release();
    }

    private File link(String name, File target) throws IOException {
        File link = new File(tmp.getRoot(), name);
        Files.createSymbolicLink(link.toPath(), target.toPath());
        return link;
    }

    // FR-MULTIPART-007 AC-11: the copy goes to the target of the link, so that is the file a failure leaves behind
    @Test
    public void FR_MULTIPART_007_AC11_failedSaveToADanglingLinkDeletesTheTargetAndKeepsTheLink() throws IOException {
        File target = new File(tmp.getRoot(), "target.bin");
        File link = link("link.bin", target);
        for (Step step : Step.values()) {
            opened.clear();
            IOException full = new IOException("No space left on device");
            DefaultUploadFile f = part(true, failing(1, step, full));
            assertSaveThrows(full, f, link);
            assertFalse(step + ": the partial copy is gone", target.exists());
            assertTrue(step + ": the link stays", Files.isSymbolicLink(link.toPath()));
            f.release();
        }
    }

    // FR-MULTIPART-007 AC-11: Java 8 remembers canonical paths for 30 s, so the path check an app makes before save
    // must not hide the target. Our test JVMs run without that cache, so this one runs in a JVM of its own.
    @Test
    public void FR_MULTIPART_007_AC11_canonicalPathReadBeforeTheSaveDoesNotHideTheTarget() throws Exception {
        File target = new File(tmp.getRoot(), "target.bin");
        File link = link("link.bin", target);
        // the Java 8 launcher resolves the enclosing class too, which needs the test fixtures
        String classPath = String.join(File.pathSeparator, location(CachedCanonicalPathProbe.class),
                location(DefaultUploadFile.class), location(InMemoryHttpAdapter.class));
        File log = tmp.newFile("probe.log");
        Process probe = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(),
                "-Dsun.io.useCanonCaches=true", "-cp", classPath, CachedCanonicalPathProbe.class.getName(), link.getPath())
                .redirectErrorStream(true).redirectOutput(log).start();
        try {
            assertTrue("the probe ended", probe.waitFor(60, TimeUnit.SECONDS));
        } finally {
            probe.destroyForcibly();
        }
        assertEquals("the save failed as planned", "disk full",
                new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8).trim());
        assertFalse("the partial copy is gone", target.exists());
        assertTrue("the link stays", Files.isSymbolicLink(link.toPath()));
    }

    private static String location(Class<?> c) throws Exception {
        return new File(c.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
    }

    /** Reads the canonical path of the link args[0], then saves to it with a write that fails half-way. */
    public static final class CachedCanonicalPathProbe {

        public static void main(String[] args) throws IOException {
            File link = new File(args[0]);
            link.getCanonicalPath();
            SpoolRegistry spool = new SpoolRegistry();
            spool.opener(f -> new FilterOutputStream(new FileOutputStream(f)) {
                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    out.write(b, off, len / 2);
                    throw new IOException("disk full");
                }
            });
            try {
                new DefaultUploadFile("f", "a.bin", null, 4, new byte[4], null, spool).save(link);
            } catch (IOException e) {
                System.out.println(e.getMessage());
            }
        }
    }

    // FR-MULTIPART-007 AC-9: a failed save keeps the content, so the handler can try again; the request end deletes it
    @Test
    public void FR_MULTIPART_007_AC9_requestEndDeletesTheTempFileOfAFailedSave() {
        File dest = new File(tmp.getRoot(), "new.bin");
        byte[] b = body(30000);
        for (boolean retry : new boolean[] {false, true}) {
            opened.clear();
            seen.clear();
            // the temp file is the first one opened, the destination of the first save the second
            assertEquals(200, post(spoolingSettings(), failing(2, Step.WRITE, new IOException("full")), b, b.length,
                    (req, res) -> {
                        UploadFile f = req.requireFile("f0");
                        try {
                            f.save(dest);
                        } catch (IOException e) {
                            seen.add(e.getMessage());
                            seen.add(dir.list().length);
                        }
                        if (retry) {
                            f.save(dest);
                        }
                        res.send("ok");
                    }));
            assertEquals(Arrays.<Object>asList("full", 1), seen);
            assertEquals(retry ? 30000 : 0, dest.length());
        }
    }

    // FR-MULTIPART-007 AC-10: the API 21 half is the animal-sniffer task, which every build of this module runs
    @Test
    public void FR_MULTIPART_007_AC10_changedClassesAreJava8Bytecode() throws IOException {
        for (Class<?> c : new Class<?>[] {DefaultUploadFile.class, MultipartParser.class, SpoolingBuffer.class,
            SpoolRegistry.class, SpoolRegistry.Opener.class}) {
            try (InputStream in = c.getResourceAsStream(c.getName().substring(c.getName().lastIndexOf('.') + 1) + ".class")) {
                byte[] b = MultipartParserTest.readAll(in);
                assertEquals(c.getName(), 52, (b[6] & 0xff) << 8 | b[7] & 0xff);
            }
        }
    }
}
