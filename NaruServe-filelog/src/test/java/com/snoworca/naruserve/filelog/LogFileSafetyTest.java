package com.snoworca.naruserve.filelog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** What the file logger lets into a line, and who may read its files. */
public class LogFileSafetyTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static String mode(File f) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(f.toPath()));
    }

    private static void assumePosix() {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    }

    // SEC-APP-011 AC-1
    @Test
    public void SEC_APP_011_AC1_exceptionTextCannotStartALine() throws IOException {
        File dir = new File(tmp.getRoot(), "logs");
        String forged = "2026-01-01T00:00:00.000+0900 INFO admin logged in";
        RuntimeException error = new RuntimeException("top\n" + forged, new RuntimeException("cause\r" + forged));
        error.addSuppressed(new RuntimeException("suppressed\r\n" + forged));
        try (RotatingFileLogger logger = RotatingFileLogger.builder().directory(dir).build()) {
            logger.error("failed", error);
        }
        String text = new String(Files.readAllBytes(new File(dir, "naruserve.log").toPath()), StandardCharsets.UTF_8);
        String[] lines = text.split("[\r\n]+");
        assertTrue(lines[0], lines[0].endsWith(" ERROR failed"));
        for (int i = 1; i < lines.length; i++) {
            assertFalse(lines[i], lines[i].startsWith("2026"));
        }
        assertTrue(text, text.contains("\njava.lang.RuntimeException: top\\n" + forged + "\n\tat "));
        assertTrue(text, text.contains("\nCaused by: java.lang.RuntimeException: cause\\r" + forged + "\n"));
        assertTrue(text, text.contains("\n\tSuppressed: java.lang.RuntimeException: suppressed\\r\\n" + forged + "\n"));
    }

    // SEC-APP-012 AC-1, AC-2
    @Test
    public void SEC_APP_012_AC1_AC2_createdDirectoryAndFilesAreOwnerOnlyAlsoAfterRotation() throws IOException {
        assumePosix();
        File dir = new File(tmp.getRoot(), "a/logs");
        try (RotatingFileLogger logger = RotatingFileLogger.builder().directory(dir).maxFileBytes(100).maxFiles(3)
                .build()) {
            for (int i = 0; i < 10; i++) {
                logger.info("record " + i + " padding padding padding padding");
            }
        }
        assertEquals("rwx------", mode(dir));
        for (String name : new String[] {"naruserve.log", "naruserve.log.1", "naruserve.log.2"}) {
            assertEquals(name, "rw-------", mode(new File(dir, name)));
        }
    }

    // SEC-APP-012 AC-4: a reader that opens the file before its permissions are narrowed would keep reading it
    @Test(timeout = 60000)
    public void SEC_APP_012_AC4_aNewFileIsNeverReadableByOthers() throws Exception {
        assumePosix();
        File dir = tmp.newFolder("open");
        Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwxr-xr-x"));
        File live = new File(dir, "naruserve.log");
        AtomicBoolean done = new AtomicBoolean();
        Set<String> modes = new ConcurrentSkipListSet<>();
        Thread watcher = new Thread(() -> {
            while (!done.get()) {
                try {
                    modes.add(mode(live));
                } catch (IOException absent) {
                    // between two files
                }
            }
        });
        watcher.start();
        try (RotatingFileLogger logger = RotatingFileLogger.builder().directory(dir).maxFileBytes(1).maxFiles(2)
                .queueCapacity(5000).build()) {
            for (int i = 0; i < 2000; i++) {
                logger.info("record");
            }
        } finally {
            done.set(true);
            watcher.join();
        }
        assertEquals(Collections.singleton("rw-------"), modes);
        String[] names = dir.list();
        Arrays.sort(names);
        assertEquals("[naruserve.log, naruserve.log.1]", Arrays.toString(names));
    }

    // SEC-APP-012 AC-5
    @Test
    public void SEC_APP_012_AC5_aLinkToAMissingFileStaysALink() throws IOException {
        assumePosix();
        File dir = tmp.newFolder("linked");
        File target = new File(tmp.getRoot(), "target.log");
        File live = new File(dir, "naruserve.log");
        Files.createSymbolicLink(live.toPath(), target.toPath());
        try (RotatingFileLogger logger = RotatingFileLogger.builder().directory(dir).build()) {
            logger.info("through the link");
        }
        assertTrue(Files.isSymbolicLink(live.toPath()));
        assertTrue(new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8).contains("through the link"));
        assertEquals("rw-------", mode(target));
    }

    // SEC-APP-012 AC-3
    @Test
    public void SEC_APP_012_AC3_anExistingDirectoryAndFileKeepTheirPermissions() throws IOException {
        assumePosix();
        File dir = tmp.newFolder("shared");
        Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwxr-x---"));
        File live = new File(dir, "naruserve.log");
        Files.write(live.toPath(), "old\n".getBytes(StandardCharsets.UTF_8));
        Files.setPosixFilePermissions(live.toPath(), PosixFilePermissions.fromString("rw-r-----"));
        try (RotatingFileLogger logger = RotatingFileLogger.builder().directory(dir).build()) {
            logger.info("new");
        }
        assertEquals("rwxr-x---", mode(dir));
        assertEquals("rw-r-----", mode(live));
        assertTrue(new String(Files.readAllBytes(live.toPath()), StandardCharsets.UTF_8).startsWith("old\n"));
    }
}
