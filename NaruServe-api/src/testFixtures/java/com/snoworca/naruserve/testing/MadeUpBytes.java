package com.snoworca.naruserve.testing;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.NullMarked;

/**
 * A stream of zero bytes that exist only as a position, so that gigabytes are read without being stored and skipped
 * without a read. A read that asks for no byte fails the test.
 */
@NullMarked
public final class MadeUpBytes extends InputStream {

    /** The length that every read asked for, in order; empty unless {@link #noting} made the stream. */
    public final List<Integer> reads = new ArrayList<>();
    private final boolean note;
    private long left;

    public MadeUpBytes(long length) {
        this(length, false);
    }

    private MadeUpBytes(long length, boolean note) {
        this.left = length;
        this.note = note;
    }

    /** A stream that keeps its {@link #reads}. */
    public static MadeUpBytes noting(long length) {
        return new MadeUpBytes(length, true);
    }

    /** The bytes that were neither read nor skipped. */
    public long left() {
        return left;
    }

    @Override
    public int read() {
        return read(new byte[1], 0, 1) < 0 ? -1 : 0;
    }

    @Override
    public int read(byte[] b, int off, int len) {
        if (len <= 0) {
            throw new AssertionError("asked for " + len + " bytes");
        }
        if (note) {
            reads.add(len);
        }
        if (left == 0) {
            return -1;
        }
        int n = (int) Math.min(len, left);
        Arrays.fill(b, off, off + n, (byte) 0);
        left -= n;
        return n;
    }

    @Override
    public long skip(long n) {
        long skipped = Math.max(0, Math.min(n, left));
        left -= skipped;
        return skipped;
    }
}
