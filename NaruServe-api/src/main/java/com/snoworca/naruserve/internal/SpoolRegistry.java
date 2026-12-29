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

    private static final String PREFIX = "naru-upload-";

    private final Set<File> open = new LinkedHashSet<>();
    private boolean closed;
    private volatile Deleter deleter = f -> f.delete() || !f.exists();
    private volatile Opener opener = FileOutputStream::new;
    private volatile OwnerOnlyFiles.Creator creator = dir -> File.createTempFile(PREFIX, ".tmp", dir);

    void deleter(Deleter d) {
        deleter = d;
    }

    void opener(Opener o) {
        opener = o;
    }

    /** A test hook that looks at the directory a file is created in. */
    void creator(OwnerOnlyFiles.Creator c) {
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
        File f = OwnerOnlyFiles.create(dir, PREFIX, creator);
        synchronized (this) {
            if (!closed) {
                open.add(f);
                return f;
            }
        }
        f.delete();
        throw new HttpException(500, "upload spool is closed");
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
