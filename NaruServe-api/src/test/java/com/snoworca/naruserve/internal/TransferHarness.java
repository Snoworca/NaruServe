package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.Response;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** One app whose handler a test gives per request, on {@link FakeTransferTime}, and exchanges that note what passes. */
final class TransferHarness {

    interface Body {
        void on(Request req, Response res) throws Exception;
    }

    final RecordingLogger log = new RecordingLogger();
    final FakeTransferTime time = new FakeTransferTime();
    /** What {@link #listen} heard, as {@code transferred/total}. */
    final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    final DefaultRestApp app = (DefaultRestApp) RestApp.builder().httpAdapter(new InMemoryHttpAdapter())
            .jsonCodec(new StubJsonCodec()).logger(log).build();
    volatile Request request;
    volatile Response response;
    private volatile Body body;
    private volatile Throwable thrown;

    TransferHarness() {
        app.use("/s", (req, res, next) -> {
            request = req;
            response = res;
            time.installOn(req, res);
            guarded(body, req, res);
        });
        app.ws("/s", (req, socket) -> { });
        app.freeze();
    }

    private void guarded(Body handler, Request req, Response res) {
        try {
            handler.on(req, res);
        } catch (Throwable e) {
            thrown = e;
        }
    }

    void listen(long transferred, long total) {
        calls.add(transferred + "/" + total);
    }

    /** Runs {@code handler} for {@code ex}, when {@code late} on this thread after the real one returned. */
    void run(Exchange ex, boolean late, Body handler) {
        thrown = null;
        body = late ? (req, res) -> { } : handler;
        app.dispatcher().handle(ex);
        if (late) {
            guarded(handler, request, response);
        }
        if (thrown != null) {
            throw new AssertionError(thrown);
        }
    }

    Exchange run(Exchange ex, Body handler) {
        run(ex, false, handler);
        return ex;
    }

    /** {@link #run} on a thread of its own, which a test joins with {@link #join}. */
    Thread start(Exchange ex, boolean late, Body handler) {
        Thread thread = new Thread(() -> run(ex, late, handler), "transfer-harness");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    void join(Thread thread) throws InterruptedException {
        thread.join(TimeUnit.SECONDS.toMillis(20));
        if (thread.isAlive()) {
            throw new AssertionError("the transfer still runs");
        }
        if (thrown != null) {
            throw new AssertionError(thrown);
        }
    }

    /** The bytes that passed one point: when, on which thread and how many. */
    static final class Passes {
        final List<Long> at = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> sizes = Collections.synchronizedList(new ArrayList<>());
        final List<Thread> threads = Collections.synchronizedList(new ArrayList<>());

        void add(long now, int bytes) {
            at.add(now);
            sizes.add(bytes);
            threads.add(Thread.currentThread());
        }

        long sum() {
            long sum = 0;
            for (int n : new ArrayList<>(sizes)) {
                sum += n;
            }
            return sum;
        }
    }

    /** A request of {@code method} whose response writes are noted, with {@link #beforeWrite} at the start of each. */
    final class Exchange extends LifecycleExchange {
        final Passes writes = new Passes();
        final InputStream upload;
        volatile Runnable beforeWrite = () -> { };
        /** Runs after a write went through. */
        volatile Runnable afterWrite = () -> { };
        /** As a custom adapter that leaves {@code onAbort} at its default. */
        boolean reportsNoAbort;
        /** Runs at the start of {@link #abort}; what it throws, the abort of the adapter throws. */
        volatile Runnable beforeAbort = () -> { };

        Exchange(String method, InputStream upload, String... headers) {
            super(method, "/s", new byte[0], headers);
            this.upload = upload;
        }

        @Override
        public void onAbort(Runnable listener) {
            if (!reportsNoAbort) {
                super.onAbort(listener);
            }
        }

        @Override
        public void abort() {
            beforeAbort.run();
            super.abort();
        }

        @Override
        public InputStream requestBody() {
            return upload == null ? super.requestBody() : upload;
        }

        @Override
        public OutputStream commit(int status, List<Map.Entry<String, String>> headers, long length) {
            OutputStream out = super.commit(status, headers, length);
            return new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    write(new byte[] {(byte) b}, 0, 1);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    beforeWrite.run();
                    out.write(b, off, len);
                    writes.add(time.nanoTime(), len);
                    afterWrite.run();
                }

                @Override
                public void flush() throws IOException {
                    out.flush();
                }
            };
        }
    }

    Exchange get(String... headers) {
        return new Exchange("GET", null, headers);
    }

    Exchange post(InputStream upload, String... headers) {
        return new Exchange("POST", upload, headers);
    }

    /** {@code left} zero bytes that fill every read, up to {@link #most}; it notes the length asked of each. */
    final class Source extends InputStream {
        final Passes asked = new Passes();
        volatile Runnable beforeRead = () -> { };
        volatile int closes;
        /** The most bytes that one read or skip gives. */
        volatile int most = Integer.MAX_VALUE;
        private long left;

        Source(long left) {
            this.left = left;
        }

        private int take(long wanted) {
            beforeRead.run();
            int n = (int) Math.min(Math.min(wanted, most), left);
            left -= n;
            asked.add(time.nanoTime(), (int) wanted);
            return n;
        }

        @Override
        public int read() {
            return take(1) == 0 ? -1 : 0;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            int n = take(len);
            return n == 0 && len > 0 ? -1 : n;
        }

        @Override
        public long skip(long n) {
            return take(n);
        }

        @Override
        public void close() {
            closes++;
        }
    }
}
