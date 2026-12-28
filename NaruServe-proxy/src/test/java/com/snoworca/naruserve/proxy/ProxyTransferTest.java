package com.snoworca.naruserve.proxy;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.internal.FakeTransferTime;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** An upload that a middleware limits and reports before a proxy mount forwards it. */
public class ProxyTransferTest {

    private static final int SIZE = 20000;

    // FR-HTTP-040 AC-5: with a declared length, chunked, and without a length header, which the proxy reads one byte of
    // first
    @Test(timeout = 30000)
    public void FR_HTTP_040_AC5_theForwardedUploadIsLimitedAndReported() throws Exception {
        byte[] sent = new byte[SIZE];
        for (int i = 0; i < SIZE; i++) {
            sent[i] = (byte) (i * 31);
        }
        String[][] framings = {{"Content-Length", "" + SIZE}, {"Transfer-Encoding", "chunked"}, {}};
        for (String[] framing : framings) {
            for (boolean paced : new boolean[] {false, true}) {
                String name = Arrays.toString(framing) + paced;
                FakeTransferTime time = new FakeTransferTime();
                List<String> calls = new ArrayList<>();
                InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
                TestApp t = TestApp.create(adapter);
                try (RawBackend backend = RawBackend.answering(RawBackend.response(200, "ok"))) {
                    t.app().use((req, res, next) -> {
                        time.installOn(req, res);
                        if (paced) {
                            req.throttle(50000).onProgress((transferred, total) -> calls.add(transferred + "/" + total));
                        }
                        next.run();
                    });
                    t.app().use("/api", Proxy.to(backend.url()));
                    t.start();
                    ClientRequest upload = ClientRequest.of("POST", "/api/x").body(sent);
                    if (framing.length > 0) {
                        upload.header(framing[0], framing[1]);
                    }
                    ClientResponse answer = adapter.send(upload);
                    assertEquals(name, 200, answer.status());
                    assertEquals(name, "ok", answer.text());
                    assertArrayEquals(name, sent, backend.onlyRequest().body);
                    if (paced) {
                        assertTrue(name + time.waited(), time.waited() >= 299999000L && time.waited() <= 500000000L);
                        assertEquals(name, SIZE + (framing.length > 0 && framing[1].equals("" + SIZE) ? "/" + SIZE : "/-1"),
                                calls.get(calls.size() - 1));
                    } else {
                        assertEquals(name, 0, time.waits().size());
                    }
                } finally {
                    t.app().shutdown(5, TimeUnit.SECONDS);
                }
            }
        }
    }
}
