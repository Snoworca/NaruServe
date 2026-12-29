package com.snoworca.naruserve.internal;

import java.io.File;
import java.io.IOException;
import java.util.UUID;

/** Creates files that only their owner can read and write, best effort where the file system has no such permissions. */
// @req SEC-MULTIPART-001 AC-1; SEC-APP-012 AC-1
public final class OwnerOnlyFiles {

    /** Creates an empty file in a directory and returns it. */
    public interface Creator {
        File create(File dir) throws IOException;
    }

    private OwnerOnlyFiles() {
    }

    /**
     * An owner-only file in {@code dir} under the name {@code creator} gave it. {@code java.io} creates with the
     * permissions of the umask, and whoever opens the file before they are narrowed keeps reading it, so it is made
     * and narrowed in a directory only the owner can enter and then moved. An existing file is never replaced.
     */
    public static File create(File dir, String stagingPrefix, Creator creator) throws IOException {
        File staging = new File(dir, stagingPrefix + UUID.randomUUID() + ".dir");
        if (!staging.mkdir()) {
            throw new IOException("cannot create an owner-only file in " + dir);
        }
        try {
            restrict(staging);
            staging.setExecutable(true, true);
            File made = creator.create(staging);
            restrict(made);
            File f = new File(dir, made.getName());
            if (f.exists() || !made.renameTo(f)) {
                made.delete();
                throw new IOException("cannot create an owner-only file in " + dir);
            }
            return f;
        } finally {
            staging.delete();
        }
    }

    /** Leaves reading and writing to the owner and executing to nobody. */
    public static void restrict(File f) {
        f.setReadable(false, false);
        f.setReadable(true, true);
        f.setWritable(false, false);
        f.setWritable(true, true);
        f.setExecutable(false, false);
    }
}
