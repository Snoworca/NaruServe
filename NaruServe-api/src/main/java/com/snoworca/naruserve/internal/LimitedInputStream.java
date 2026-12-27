package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.BodyTooLargeException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Fails a read once more than {@code limit} bytes came from the source, with or without a declared length. A
 * declared length within the limit ends the body there and the source is never read past it. Without a declared
 * length it hands out at most {@code limit} bytes, then takes one probe byte from the source; a probe byte fails the
 * read.
 */
// @req FR-HTTP-020
// @req FR-JSON-001
public final class LimitedInputStream extends FilterInputStream {

    /** The largest limit of a streamed body, 1 TiB; a body held in memory has {@link JsonBodyReader#MAX_LIMIT}. */
    // @req IR-APP-010
    static final long MAX_STREAMED_LIMIT = 1099511627776L;

    private final long limit;
    private final long declaredLength;
    /** Bytes the body may hold: the declared length when known and within the limit, else the limit. */
    private final long cap;
    private long count;
    private volatile boolean overrun;

    /** {@code declaredLength} is the request Content-Length, or -1 when absent. */
    // @req FR-HTTP-020
    public LimitedInputStream(InputStream source, long limit, long declaredLength) {
        super(source);
        if (limit <= 0) {
            throw new IllegalArgumentException("body limit must be positive: " + limit);
        }
        this.limit = limit;
        this.declaredLength = declaredLength;
        this.cap = declaredLength >= 0 && declaredLength <= limit ? declaredLength : limit;
    }

    // @req FR-HTTP-020
    @Override
    public int read() throws IOException {
        checkLimit();
        if (count == cap) {
            return probe();
        }
        int r = in.read();
        if (r >= 0) {
            count++;
        }
        return r;
    }

    // @req FR-HTTP-020
    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        checkLimit();
        if (len == 0) {
            return 0;
        }
        long room = cap - count;
        if (room == 0) {
            return probe();
        }
        int n = in.read(b, off, (int) Math.min(len, room));
        if (n > 0) {
            count += n;
        }
        return n;
    }

    // @req FR-HTTP-020
    @Override
    public long skip(long n) throws IOException {
        checkLimit();
        long room = cap - count;
        if (room == 0) {
            return n <= 0 ? 0 : Math.max(0, probe());
        }
        long s = in.skip(Math.min(n, room));
        if (s > 0) {
            count += s;
        }
        return s;
    }

    /** {@code bytes} checked against 1..{@link JsonBodyReader#MAX_LIMIT}, the range of a body held in memory. */
    // @req IR-JSON-002
    // @req IR-MULTIPART-001
    static long byteLimit(String name, long bytes) {
        return byteLimit(name, bytes, JsonBodyReader.MAX_LIMIT);
    }

    /** {@code bytes} checked against 1..{@link #MAX_STREAMED_LIMIT}, the range of a streamed body. */
    // @req IR-APP-009
    // @req IR-APP-010
    // @req FR-HTTP-031
    // @req FR-HTTP-038
    static long streamedByteLimit(String name, long bytes) {
        return byteLimit(name, bytes, MAX_STREAMED_LIMIT);
    }

    private static long byteLimit(String name, long bytes, long max) {
        if (bytes < 1 || bytes > max) {
            throw new IllegalArgumentException(name + " must be in 1.." + max + " bytes: " + bytes);
        }
        return bytes;
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public synchronized void mark(int readlimit) {
        // Unsupported: a reset would let bytes be counted twice or not at all.
    }

    @Override
    public synchronized void reset() throws IOException {
        throw new IOException("mark/reset not supported");
    }

    /**
     * At the cap: a declared length ends the body; otherwise takes one more byte from the source, so byte limit+1
     * is detected but never handed out.
     */
    private int probe() throws IOException {
        if (declaredLength >= 0 || in.read() < 0) {
            return -1;
        }
        count++;
        throw tooLarge();
    }

    /** A declared length over the limit fails before the source is touched; so does any read after a failure. */
    private void checkLimit() throws BodyTooLargeException {
        if (declaredLength > limit || count > limit) {
            throw tooLarge();
        }
    }

    private BodyTooLargeException tooLarge() {
        overrun = true;
        return new BodyTooLargeException(limit);
    }

    /** True once a read failed for the limit, also when a codec wrapped or swallowed that failure. */
    // @req FR-JSON-001
    public boolean overrun() {
        return overrun;
    }
}
