package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.HttpException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The open temporary upload files of one app; no static state. */
// @req FR-MULTIPART-004
// @req FR-MULTIPART-006
public final class SpoolRegistry {

    /** Deletes a file; true when it is gone. A test hook replaces it to make a delete fail. */
    interface Deleter {
        boolean delete(File f);
    }

    /** Opens a file for writing, creating or truncating it. A test hook replaces it to make a write fail. */
    interface Opener {
        OutputStream open(File f) throws IOException;
    }

    /** Creates an empty file with a new name in a directory. A test hook replaces it to look at that directory. */
    interface Creator {
        File create(File dir) throws IOException;
    }

    private static final String PREFIX = "naru-upload-";

    private final Set<File> open = new LinkedHashSet<>();
    private boolean closed;
    private volatile Deleter deleter = f -> f.delete() || !f.exists();
    private volatile Opener opener = FileOutputStream::new;
    private volatile Creator creator = dir -> File.createTempFile(PREFIX, ".tmp", dir);

    void deleter(Deleter d) {
        deleter = d;
    }

    void opener(Opener o) {
        opener = o;
    }

    void creator(Creator c) {
        creator = c;
    }

    /** A stream that writes {@code f}, a temp file or the destination of a save. */
    // @req FR-MULTIPART-007
    OutputStream openForWriting(File f) throws IOException {
        return opener.open(f);
    }

    /** A new server-named temp file in {@code dir}, never named after client input; HttpException(500) once closed. */
    // @req FR-MULTIPART-004
    public File createTemp(File dir) throws IOException {
        synchronized (this) {
            if (closed) {
                throw new HttpException(500, "upload spool is closed");
            }
        }
        File f = createPrivately(dir);
        synchronized (this) {
            if (!closed) {
                open.add(f);
                return f;
            }
        }
        f.delete();
        throw new HttpException(500, "upload spool is closed");
    }

    /**
     * An owner-only temp file in {@code dir}. {@code java.io} creates with the permissions of the umask, and whoever
     * opens the file before they are narrowed keeps reading it, so it is made and narrowed in a directory only the
     * owner can enter and then moved.
     */
    // @req SEC-MULTIPART-001
    private File createPrivately(File dir) throws IOException {
        File staging = new File(dir, PREFIX + UUID.randomUUID() + ".dir");
        if (!staging.mkdir()) {
            throw new IOException("cannot create an upload temp file in " + dir);
        }
        try {
            ownerOnly(staging);
            staging.setExecutable(false, false);
            staging.setExecutable(true, true);
            File made = creator.create(staging);
            ownerOnly(made);
            File f = new File(dir, made.getName());
            if (f.exists() || !made.renameTo(f)) {
                made.delete();
                throw new IOException("cannot create an upload temp file in " + dir);
            }
            return f;
        } finally {
            staging.delete();
        }
    }

    private static void ownerOnly(File f) {
        f.setReadable(false, false);
        f.setReadable(true, true);
        f.setWritable(false, false);
        f.setWritable(true, true);
    }

    /** Deletes {@code f} and stops tracking it; a failed delete keeps it tracked so the stop cleanup retries it. */
    // @req FR-MULTIPART-004
    public void forget(File f) {
        if (deleter.delete(f)) {
            synchronized (this) {
                open.remove(f);
            }
        }
    }

    /** Deletes every open temp file, then refuses new ones. */
    // @req FR-MULTIPART-006
    public void closeAndDeleteAll() {
        List<File> files;
        synchronized (this) {
            closed = true;
            files = new ArrayList<>(open);
            open.clear();
        }
        Deleter d = deleter;
        for (File f : files) {
            d.delete(f);
        }
    }
}
