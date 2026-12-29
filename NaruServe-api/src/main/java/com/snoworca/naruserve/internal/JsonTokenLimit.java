package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.HttpException;
import java.io.FilterReader;
import java.io.IOException;
import java.io.Reader;

/**
 * Counts the structural tokens of the JSON text read through it, the characters <code>{</code>, {@code [} and
 * {@code ,} outside strings, and fails with {@code HttpException(413)} once there are more than {@link #of} allows. A
 * codec builds at least one object for each, so this bounds what a short body can expand into.
 */
// @req SEC-JSON-001
final class JsonTokenLimit extends FilterReader {

    /** One token per this many bytes: ordinary documents, small records included, stay below it. */
    private static final int BYTES_PER_TOKEN = 4;

    private final long limit;
    private long tokens;
    private boolean inString;
    private boolean escaped;

    JsonTokenLimit(Reader in, long jsonLimit) {
        super(in);
        this.limit = of(jsonLimit);
    }

    /** The tokens a body under {@code jsonLimit} may hold, never fewer than the default limit allows. */
    static long of(long jsonLimit) {
        return Math.max(jsonLimit, JsonBodyReader.DEFAULT_LIMIT) / BYTES_PER_TOKEN;
    }

    /** Whether the text held too many tokens, also when the codec swallowed the failure. */
    boolean exceeded() {
        return tokens > limit;
    }

    @Override
    public int read() throws IOException {
        check();
        int c = in.read();
        if (c >= 0) {
            count((char) c);
            check();
        }
        return c;
    }

    @Override
    public int read(char[] buf, int off, int len) throws IOException {
        check();
        int n = in.read(buf, off, len);
        for (int i = off; i < off + n; i++) {
            count(buf[i]);
        }
        check();
        return n;
    }

    @Override
    public long skip(long n) throws IOException {
        long skipped = 0;
        while (skipped < n && read() >= 0) {
            skipped++;
        }
        return skipped;
    }

    @Override
    public boolean markSupported() {
        return false; // a reset would count characters twice
    }

    @Override
    public void mark(int readAheadLimit) throws IOException {
        throw new IOException("mark/reset not supported");
    }

    private void count(char c) {
        if (inString) {
            if (escaped) {
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '"') {
                inString = false;
            }
        } else if (c == '"') {
            inString = true;
        } else if (c == ',' || c == '{' || c == '[') {
            tokens++;
        }
    }

    private void check() {
        if (exceeded()) {
            throw tooMany();
        }
    }

    HttpException tooMany() {
        return new HttpException(413, "JSON body with more than " + limit + " values");
    }
}
