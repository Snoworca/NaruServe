package com.snoworca.naruserve.testing;

import com.snoworca.naruserve.spi.ExchangeHandler;
import com.snoworca.naruserve.spi.HttpAdapter;
import com.snoworca.naruserve.spi.HttpExchange;
import com.snoworca.naruserve.spi.ServerSettings;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * An adapter in front of the real one under test: it keeps the last exchange and the server-side time of the first and
 * the last body write and body read, which a client behind the buffers of the engine and the sockets cannot see.
 */
@NullMarked
public final class ExchangeTap implements HttpAdapter {

    /** The time from the first to the last pass of one body and the bytes that passed. */
    public static final class Span {
        private long first;
        private long last;
        private long bytes;

        synchronized void passed(long n) {
            if (n > 0) {
                last = System.nanoTime();
                if (bytes == 0) {
                    first = last;
                }
                bytes += n;
            }
        }

        public synchronized long bytes() {
            return bytes;
        }

        public synchronized double seconds() {
            return (last - first) / 1e9;
        }

        /** The average in bytes per second. */
        public synchronized double rate() {
            return bytes / seconds();
        }
    }

    private final HttpAdapter adapter;
    private volatile @Nullable HttpExchange exchange;
    private volatile Span written = new Span();
    private volatile Span read = new Span();

    public ExchangeTap(HttpAdapter adapter) {
        this.adapter = adapter;
    }

    /** The exchange of the last request. */
    public HttpExchange exchange() {
        HttpExchange last = exchange;
        if (last == null) {
            throw new AssertionError("no request yet");
        }
        return last;
    }

    /** The body writes of the last request. */
    public Span written() {
        return written;
    }

    /** The body reads of the last request. */
    public Span read() {
        return read;
    }

    private ExchangeHandler tapped(ExchangeHandler handler) {
        return ex -> {
            Span out = new Span();
            Span in = new Span();
            written = out;
            read = in;
            HttpExchange tapped = (HttpExchange) Proxy.newProxyInstance(HttpExchange.class.getClassLoader(),
                    new Class<?>[] {HttpExchange.class}, (proxy, method, args) -> {
                        Object result;
                        try {
                            result = method.invoke(ex, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                        switch (method.getName()) {
                            case "commit":
                                return new TappedOutput((OutputStream) result, out);
                            case "requestBody":
                                return new TappedInput((InputStream) result, in);
                            default:
                                return result;
                        }
                    });
            exchange = tapped;
            handler.handle(tapped);
        };
    }

    private static final class TappedOutput extends FilterOutputStream {
        private final Span span;

        TappedOutput(OutputStream out, Span span) {
            super(out);
            this.span = span;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            span.passed(1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            span.passed(len);
        }
    }

    private static final class TappedInput extends FilterInputStream {
        private final Span span;

        TappedInput(InputStream in, Span span) {
            super(in);
            this.span = span;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            span.passed(b < 0 ? 0 : 1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = in.read(b, off, len);
            span.passed(n);
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long s = in.skip(n);
            span.passed(s);
            return s;
        }
    }

    @Override
    public void bind(String host, int port, ExchangeHandler handler) throws IOException {
        adapter.bind(host, port, tapped(handler));
    }

    @Override
    public void bind(ServerSettings settings, ExchangeHandler handler) throws IOException {
        adapter.bind(settings, tapped(handler));
    }

    @Override
    public int boundPort() {
        return adapter.boundPort();
    }

    @Override
    public void stop(long timeout, TimeUnit unit) {
        adapter.stop(timeout, unit);
    }

    @Override
    public void release() {
        adapter.release();
    }

    @Override
    public boolean isSecure() {
        return adapter.isSecure();
    }
}
