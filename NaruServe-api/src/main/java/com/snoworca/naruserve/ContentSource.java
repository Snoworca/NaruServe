package com.snoworca.naruserve;

import java.io.IOException;
import java.io.InputStream;
import org.jspecify.annotations.Nullable;

/**
 * Content that is not a {@link java.io.File}, for {@link Response#file(ContentSource, String)} and
 * {@link Response#download(ContentSource, String)}: an object in remote storage, a database value or any other bytes
 * that can be read from a given position.
 */
// @req IR-HTTP-016
public interface ContentSource {

    /** The number of bytes from position 0 to the end. */
    long length();

    /** The modification time in epoch milliseconds. */
    long lastModified();

    /** The complete entity tag with its quotes, for example {@code "v1"} or {@code W/"v1"}, or null for none. */
    @Nullable String etag();

    /** Opens the content at byte {@code offset}: the first byte read is the byte at that position. */
    InputStream open(long offset) throws IOException;

    /** Releases what the source itself holds, apart from an opened stream. The default does nothing. */
    default void close() throws IOException {
    }
}
