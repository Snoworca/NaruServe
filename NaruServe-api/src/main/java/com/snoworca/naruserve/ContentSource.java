package com.snoworca.naruserve;

import java.io.IOException;
import java.io.InputStream;
import org.jspecify.annotations.Nullable;

/**
 * Content that is not a {@link java.io.File}, for {@link Response#file(ContentSource, String)} and
 * {@link Response#download(ContentSource, String)}: an object in remote storage, a database value or any other bytes
 * that can be read from a given position.
 *
 * <p>A response reads {@link #length}, {@link #lastModified} and {@link #etag} once each before it is committed. A value
 * outside the documented ones makes the {@code res.file} or {@code res.download} call throw
 * {@link IllegalArgumentException}.
 */
// @req IR-HTTP-016
// @req FR-STATIC-014
// @req REL-STATIC-001
public interface ContentSource {

    /**
     * The number of bytes from position 0 to the end, or -1 when it is not known; the response then has no
     * {@code Content-Length} and answers no range.
     */
    long length();

    /**
     * The modification time in epoch milliseconds, or -1 when it is not known; the response then has no
     * {@code Last-Modified} and ignores date conditions.
     */
    long lastModified();

    /**
     * The complete entity tag with its quotes, for example {@code "v1"} or the weak {@code W/"v1"}, or null for none.
     * It holds US-ASCII characters only. A weak tag never makes {@code If-Range} hold.
     */
    @Nullable String etag();

    /**
     * Opens the content at byte {@code offset}: the first byte read is the byte at that position. A response calls this
     * at most once, and never when it sends no body of the source.
     */
    InputStream open(long offset) throws IOException;

    /**
     * Releases what the source itself holds, apart from an opened stream. A response calls this exactly once, however it
     * ends, after it closed the opened stream, also when the call was refused or nothing was opened; so one source serves
     * one response. An exception thrown here is logged only. The default does nothing.
     */
    default void close() throws IOException {
    }
}
