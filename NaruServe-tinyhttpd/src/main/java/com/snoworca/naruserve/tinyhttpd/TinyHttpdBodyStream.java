package com.snoworca.naruserve.tinyhttpd;

import com.snoworca.naruserve.HttpException;
import com.snoworca.tinyhttpd.http.MalformedBodyException;
import com.snoworca.tinyhttpd.http.TruncatedBodyException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;

/** The TinyHttpd request body; its client-caused failures surface as {@link HttpException}. */
// @req FR-ENGINE-005
final class TinyHttpdBodyStream extends FilterInputStream {

    /**
     * The most bytes asked of the engine at once. TinyHttpd takes a read of at least its input buffer (8192 bytes or
     * more) straight from the socket and does not count it for {@code minBodyRate}; half a buffer splits it evenly.
     */
    static final int MAX_ENGINE_READ = 4096;

    private final Runnable terminalAbort;

    TinyHttpdBodyStream(InputStream in) { this(in, () -> { }); }

    TinyHttpdBodyStream(InputStream in, Runnable terminalAbort) {
        super(in);
        this.terminalAbort = terminalAbort;
    }

    // @req IR-HTTP-009 AC-2 AC-7: mapped protocol/limit/timeout errors remain renderable while output is writable.
    private HttpException mappedOrAbort(IOException failure) throws IOException {
        try {
            return map(failure);
        } catch (IOException terminal) {
            terminalAbort.run();
            throw terminal;
        }
    }

    /**
     * {@link HttpException} 413, 408 or 400 for a size overrun, a read timeout or a truncated or malformed body, the
     * original kept as cause; any other exception, such as the response-side ContentLengthExceededException, is
     * rethrown as is. TinyHttpd's BodyTooLargeException is named in full so it cannot be confused with the public
     * {@code com.snoworca.naruserve.BodyTooLargeException} (FR-ENGINE-013 AC-4).
     */
    // @req FR-ENGINE-005
    // @req FR-ENGINE-013
    static HttpException map(IOException e) throws IOException {
        int status;
        if (e instanceof com.snoworca.tinyhttpd.http.BodyTooLargeException) {
            status = 413;
        } else if (e instanceof SocketTimeoutException) {
            status = 408;
        } else if (e instanceof TruncatedBodyException || e instanceof MalformedBodyException) {
            status = 400;
        } else {
            throw e;
        }
        return new HttpException(status, null, e);
    }

    @Override
    public int read() throws IOException {
        try {
            return super.read();
        } catch (IOException e) {
            throw mappedOrAbort(e);
        }
    }

    // @req FR-ENGINE-003 AC-5
    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        try {
            return super.read(b, off, Math.min(len, MAX_ENGINE_READ));
        } catch (IOException e) {
            throw mappedOrAbort(e);
        }
    }

    @Override
    public long skip(long n) throws IOException {
        try {
            return super.skip(n);
        } catch (IOException e) {
            throw mappedOrAbort(e);
        }
    }
}
