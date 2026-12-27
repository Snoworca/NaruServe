package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import com.snoworca.naruserve.ContentSource;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Test;

/** The framing of a ContentSource of unknown length as a raw HTTP/1.1 client sees it. */
public class ContentSourceSocketTest {

    private final RestApp app = Http.app(new TinyHttpdAdapter(), new RecordingLogger());

    @After
    public void stop() {
        app.shutdown(2, TimeUnit.SECONDS);
    }

    private static class UnknownLengthSource implements ContentSource {
        final byte[] content = new byte[20000];

        @Override
        public long length() {
            return -1;
        }

        @Override
        public long lastModified() {
            return -1;
        }

        @Override
        public @Nullable String etag() {
            return null;
        }

        @Override
        public InputStream open(long offset) {
            return new ByteArrayInputStream(content, (int) offset, content.length);
        }
    }

    private static Socket request(int port, String request) throws IOException {
        Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(10000);
        socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
        return socket;
    }

    @Test(timeout = 30000)
    public void FR_STATIC_014_AC4_unknownLengthIsChunkedForHttp11() throws IOException { // FR-STATIC-014 AC-4
        UnknownLengthSource source = new UnknownLengthSource();
        app.get("/s", (req, res) -> res.file(source, "text/plain"));
        int port = app.listen(0).port();
        String get = Http.get("/s", "Range: bytes=5-");
        try (Socket socket = request(port, get)) {
            String head = RawResponseSocketTest.readHead(socket.getInputStream());
            assertEquals(head, 200, Http.status(head));
            assertEquals(head, "chunked", Http.header(head, "Transfer-Encoding"));
            assertNull(head, Http.header(head, "Content-Length"));
            assertNull(head, Http.header(head, "Accept-Ranges"));
            assertArrayEquals(source.content, RawResponseSocketTest.readChunked(socket.getInputStream()));
        }
        try (Socket socket = request(port, get.replace("GET ", "HEAD "))) {
            String head = RawResponseSocketTest.readHead(socket.getInputStream());
            assertEquals(head, 200, Http.status(head));
            assertNull(head, Http.header(head, "Accept-Ranges"));
            assertNull(head, Http.header(head, "Content-Length"));
            assertEquals(0, RawResponseSocketTest.readToEof(socket.getInputStream()).length);
        }
    }

    // A body cut before its end has no terminating chunk, inside the handler and from another thread after it returned.
    @Test(timeout = 60000)
    public void FR_STATIC_014_AC10_aFailedSourceOfUnknownLengthIsNeverAComplete200() throws IOException { // FR-STATIC-014 AC-10
        for (int length : new int[] {1000, 150000}) {
            UnknownLengthSource failing = new UnknownLengthSource() {
                @Override
                public InputStream open(long offset) {
                    return new SequenceInputStream(new ByteArrayInputStream(new byte[length]), new InputStream() {
                        @Override
                        public int read() throws IOException {
                            throw new IOException("source failed");
                        }
                    });
                }
            };
            app.get("/now-" + length, (req, res) -> res.file(failing, "text/plain"));
            app.get("/late-" + length, (req, res, next) -> new Thread(() -> {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
                res.file(failing, "text/plain");
            }, "late-answer").start());
        }
        int port = app.listen(0).port();
        for (String path : new String[] {"/now-1000", "/now-150000", "/late-1000", "/late-150000"}) {
            try (Socket socket = request(port, Http.get(path))) {
                String answer = Http.readAll(socket.getInputStream());
                assertFalse(path, answer.startsWith("HTTP/1.1 200")
                        && (answer.endsWith("\r\n0\r\n\r\n") || answer.contains("\r\nContent-Length:")));
            }
        }
    }
}
