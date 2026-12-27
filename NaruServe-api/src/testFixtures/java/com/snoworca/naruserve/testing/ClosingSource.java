package com.snoworca.naruserve.testing;

import com.snoworca.naruserve.ContentSource;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * A {@link ContentSource} that keeps the order of its {@code open}, body reads and closes, and fails where a test asks
 * for it. The byte at position p is {@code (byte) p}. Consecutive reads are one {@code "read"} event.
 */
@NullMarked
public class ClosingSource implements ContentSource {

    /** The modification time of every source: Tue, 14 Nov 2023 22:13:20 GMT. */
    public static final long MODIFIED = 1700000000123L;
    public static final String LAST_MODIFIED = "Tue, 14 Nov 2023 22:13:20 GMT";
    public static final String TAG = "\"v1\"";

    private final long length;
    private final long end;
    private final List<String> events = new ArrayList<>();
    private final CountDownLatch closed = new CountDownLatch(1);

    /** Thrown by {@link #open}. */
    public volatile @Nullable Throwable openFailure;
    /** Makes {@link #open} return null. */
    public volatile boolean openNull;
    /** Thrown by the read that starts at or behind {@link #failAt}. */
    public volatile @Nullable Throwable readFailure;
    public volatile long failAt;
    /** Thrown by the close of the opened stream. */
    public volatile @Nullable Throwable streamCloseFailure;
    /** Thrown by {@link #close}. */
    public volatile @Nullable Throwable closeFailure;
    /** Runs inside {@link #open}, before it returns or fails. */
    public volatile Runnable onOpen = () -> { };
    /** Runs at the start of every body read. */
    public volatile Runnable onRead = () -> { };

    /** Content of {@code length} bytes. */
    public ClosingSource(long length) {
        this(length, length);
    }

    /** A source that reports {@code length} and whose stream ends at {@code end}. */
    public ClosingSource(long length, long end) {
        this.length = length;
        this.end = end;
    }

    /** What happened so far, in order: {@code open(n)}, {@code read}, {@code stream.close} and {@code source.close}. */
    public synchronized List<String> events() {
        return new ArrayList<>(events);
    }

    /** {@link #events} after the first {@code source.close}, waited for up to 10 seconds. */
    public List<String> eventsOnceClosed() throws InterruptedException {
        if (!closed.await(10, TimeUnit.SECONDS)) {
            throw new AssertionError("the source was not closed: " + events());
        }
        return events();
    }

    private synchronized void event(String event) {
        if (!event.equals("read") || events.isEmpty() || !events.get(events.size() - 1).equals("read")) {
            events.add(event);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void raise(@Nullable Throwable failure) throws T {
        if (failure != null) {
            throw (T) failure;
        }
    }

    @Override
    public long length() {
        return length;
    }

    @Override
    public long lastModified() {
        return MODIFIED;
    }

    @Override
    public @Nullable String etag() {
        return TAG;
    }

    @Override
    @SuppressWarnings("NullAway")
    public InputStream open(long offset) throws IOException {
        event("open(" + offset + ")");
        onOpen.run();
        ClosingSource.<IOException>raise(openFailure);
        return openNull ? null : new Body(offset);
    }

    @Override
    public void close() throws IOException {
        event("source.close");
        closed.countDown();
        ClosingSource.<IOException>raise(closeFailure);
    }

    private final class Body extends InputStream {
        private long at;

        Body(long at) {
            this.at = at;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            event("read");
            onRead.run();
            if (at >= failAt) {
                ClosingSource.<IOException>raise(readFailure);
            }
            if (at >= end) {
                return -1;
            }
            int n = (int) Math.min(len, end - at);
            for (int i = 0; i < n; i++) {
                b[off + i] = (byte) at++;
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            event("stream.close");
            ClosingSource.<IOException>raise(streamCloseFailure);
        }
    }
}
