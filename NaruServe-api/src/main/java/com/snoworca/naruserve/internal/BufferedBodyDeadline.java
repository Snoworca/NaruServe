package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.HttpException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * The time for all of a body that is held in memory, a JSON or form body: {@code bodyReadTimeout} plus one second for
 * each {@link #BYTES_PER_SECOND} bytes it may have. A read past it throws {@code HttpException(408)}. The minimum rate
 * of the adapter alone lets a slow sender hold a worker for the whole byte limit at that rate.
 */
// @req SEC-ENGINE-011
final class BufferedBodyDeadline extends FilterInputStream {

    /** The rate the size-dependent part allows for; slow mobile links reach it. */
    static final long BYTES_PER_SECOND = 8192;

    /** The default {@code bodyReadTimeout}, for a request made without the options of an app. */
    static final long DEFAULT_READ_TIMEOUT_MILLIS = 30000;

    private final TransferTime time;
    private final long start;
    private final long allowedNanos;

    /** {@code bytes} is the declared length, or the limit of a body without one. */
    BufferedBodyDeadline(InputStream in, long bodyReadTimeoutMillis, long bytes, TransferTime time) {
        super(in);
        this.time = time;
        this.start = time.nanoTime();
        this.allowedNanos = TimeUnit.MILLISECONDS.toNanos(bodyReadTimeoutMillis + bytes * 1000 / BYTES_PER_SECOND);
    }

    @Override
    public int read() throws IOException {
        check();
        int b = in.read();
        if (b >= 0) {
            check();
        }
        return b;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        check();
        int n = in.read(b, off, len);
        if (n >= 0) {
            check(); // the end of the body is no longer slow
        }
        return n;
    }

    @Override
    public long skip(long n) throws IOException {
        check();
        return in.skip(n);
    }

    private void check() {
        if (time.nanoTime() - start > allowedNanos) {
            throw new HttpException(408);
        }
    }
}
