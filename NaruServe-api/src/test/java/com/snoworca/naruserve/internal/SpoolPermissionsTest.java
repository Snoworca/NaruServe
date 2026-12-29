package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A spooled upload temp file is readable and writable by its owner only (FR-MULTIPART-004). */
public class SpoolPermissionsTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void tempFileIsOwnerOnly() throws Exception {
        assumeTrue(Files.getFileStore(tmp.getRoot().toPath()).supportsFileAttributeView("posix"));
        File f = new SpoolRegistry().createTemp(tmp.getRoot());
        Set<PosixFilePermission> p = Files.getPosixFilePermissions(f.toPath());
        p.removeAll(EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        assertEquals(Collections.<PosixFilePermission>emptySet(), p);
    }

    private static Set<PosixFilePermission> othersOn(File f) throws IOException {
        Set<PosixFilePermission> p = Files.getPosixFilePermissions(f.toPath());
        p.removeAll(EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE));
        return p;
    }

    // SEC-MULTIPART-001 AC-1 AC-2
    @Test
    public void SEC_MULTIPART_001_AC1_theFileIsCreatedWhereNobodyElseCanReachIt() throws Exception {
        assumeTrue(Files.getFileStore(tmp.getRoot().toPath()).supportsFileAttributeView("posix"));
        SpoolRegistry spool = new SpoolRegistry();
        List<Set<PosixFilePermission>> atCreation = new ArrayList<>();
        spool.creator(dir -> {
            atCreation.add(othersOn(dir));
            return File.createTempFile("naru-upload-", ".tmp", dir);
        });
        File f = spool.createTemp(tmp.getRoot());
        assertEquals(Collections.singletonList(EnumSet.noneOf(PosixFilePermission.class)), atCreation);
        assertEquals(EnumSet.noneOf(PosixFilePermission.class), othersOn(f));
        assertEquals(tmp.getRoot(), f.getParentFile());
        assertArrayEquals(new String[] {f.getName()}, tmp.getRoot().list());
    }

    // SEC-MULTIPART-001 AC-2
    @Test
    public void SEC_MULTIPART_001_AC2_aFailedCreationLeavesNothing() {
        SpoolRegistry spool = new SpoolRegistry();
        spool.creator(dir -> {
            throw new IOException("disk full");
        });
        try {
            spool.createTemp(tmp.getRoot());
            fail("created");
        } catch (IOException expected) {
            assertEquals("disk full", expected.getMessage());
        }
        assertArrayEquals(new String[0], tmp.getRoot().list());
    }
}
