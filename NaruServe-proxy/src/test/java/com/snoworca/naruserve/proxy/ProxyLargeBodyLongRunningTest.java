package com.snoworca.naruserve.proxy;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/**
 * Uploads longer than 1 GiB through a proxy mount. {@link ProxyRequestBodyTest.HugeBodyMain} runs the proxy in a child
 * JVM with a 64 MiB heap, generates the bytes at its client and drops them at its backend, so nothing is stored
 * (FR-PROXY-023 AC-6). ProxyOptionsTest and ProxyRequestBodyTest check the limit's boundaries in the default build
 * (CON-BUILD-023 AC-4).
 */
public class ProxyLargeBodyLongRunningTest {

    private static final long ONE_GIB_PLUS_1 = 1073741825L;
    private static final long TIB = 1099511627776L;

    // FR-PROXY-023 AC-4, FR-PROXY-023 AC-6: .bodyLimit(1 TiB).totalTimeout(1, HOURS), sent with Content-Length
    @Test(timeout = 600000)
    public void fr_PROXY_023_AC4_AC6_declaredUploadKeepsItsLength() throws Exception {
        assertRelayed("length", "mount-1h", "BACKEND content-length: " + ONE_GIB_PLUS_1);
    }

    // FR-PROXY-023 AC-4, FR-PROXY-023 AC-6: the same upload sent chunked arrives chunked
    @Test(timeout = 600000)
    public void fr_PROXY_023_AC4_AC6_chunkedUploadStaysChunked() throws Exception {
        assertRelayed("chunked", "mount-1h", "BACKEND transfer-encoding: chunked");
    }

    // FR-PROXY-023 AC-5: a mount without bodyLimit in an app with rawBodyLimit(1 TiB)
    @Test(timeout = 600000)
    public void fr_PROXY_023_AC5_uploadUnderTheAppsRaisedRawBodyLimit() throws Exception {
        assertRelayed("length", "app", "BACKEND content-length: " + ONE_GIB_PLUS_1);
    }

    /** The backend got exactly one framing line, {@code framingLine}, and every byte; the client got its response. */
    private static void assertRelayed(String framing, String limitedBy, String framingLine) throws Exception {
        String output = ProxyRequestBodyTest.forwardHugeBody(framing, ONE_GIB_PLUS_1, limitedBy, TIB);
        ProxyRequestBodyTest.assertForwarded(ONE_GIB_PLUS_1, output);
        List<String> framingLines = new ArrayList<>();
        for (String line : output.split("\\R")) {
            if (line.startsWith("BACKEND ")) {
                framingLines.add(line);
            }
        }
        assertEquals(Collections.singletonList(framingLine), framingLines);
    }
}
