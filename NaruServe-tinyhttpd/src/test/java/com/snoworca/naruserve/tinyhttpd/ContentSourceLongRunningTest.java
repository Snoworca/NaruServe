package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;

import com.snoworca.naruserve.ContentSource;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Test;

/** Bodies above 4 GiB over a real socket: the source makes the bytes and the client only checksums them. */
public class ContentSourceLongRunningTest {

    private static final long LENGTH = 4294967298L;

    private final RestApp app = Http.app(new TinyHttpdAdapter(), new RecordingLogger());

    @After
    public void stop() {
        app.shutdown(2, TimeUnit.SECONDS);
    }

    /** {@link #LENGTH} bytes whose value depends on every byte of the position, so a shifted body differs. */
    private static final class GeneratedSource implements ContentSource {
        @Override
        public long length() {
            return LENGTH;
        }

        @Override
        public long lastModified() {
            return 1700000000123L;
        }

        @Override
        public @Nullable String etag() {
            return "\"generated\"";
        }

        @Override
        public InputStream open(long offset) {
            return new InputStream() {
                private long at = offset;

                @Override
                public int read() {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    if (at >= LENGTH) {
                        return -1;
                    }
                    int n = (int) Math.min(len, LENGTH - at);
                    for (int i = 0; i < n; i++, at++) {
                        b[off + i] = (byte) (at ^ at >>> 8 ^ at >>> 16 ^ at >>> 24 ^ at >>> 32);
                    }
                    return n;
                }
            };
        }
    }

    private static final class Body {
        long bytes;
        final CRC32 checksum = new CRC32();

        Body(InputStream in) throws IOException {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) >= 0; ) {
                checksum.update(b, 0, n);
                bytes += n;
            }
        }
    }

    private static void assertDelivered(int port, int status, long offset, String... headers) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(30000);
            socket.getOutputStream().write(Http.get("/big", headers).getBytes(StandardCharsets.ISO_8859_1));
            InputStream in = socket.getInputStream();
            String head = RawResponseSocketTest.readHead(in);
            assertEquals(head, status, Http.status(head));
            assertEquals(head, String.valueOf(LENGTH - offset), Http.header(head, "Content-Length"));
            Body body = new Body(in);
            assertEquals(LENGTH - offset, body.bytes);
            Body expected = new Body(new GeneratedSource().open(offset));
            assertEquals(expected.checksum.getValue(), body.checksum.getValue());
        }
    }

    @Test(timeout = 1200000)
    public void FR_STATIC_013_AC7_moreThanFourGibArriveExactly() throws IOException { // FR-STATIC-013 AC-7
        app.get("/big", (req, res) -> res.file(new GeneratedSource(), "application/octet-stream"));
        int port = app.listen(0).port();
        assertDelivered(port, 200, 0);
        assertDelivered(port, 206, 1, "Range: bytes=1-");
    }
}
