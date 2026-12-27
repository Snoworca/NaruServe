package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.RecordingLogger;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import org.junit.Test;

/** What happens to a failure of a progress listener. */
public class TransferProgressTest {

    private final RecordingLogger log = new RecordingLogger();

    // FR-HTTP-040 AC-7: the retained dispatcher path, which serves WebSocket upgrade requests, has no HttpExecution
    @Test
    public void FR_HTTP_040_AC7_bothListenersOfTheRetainedPathLogToTheApp() {
        IOException upload = new IOException("upload");
        IOException answer = new IOException("answer");
        LegacyHttpHarness app = LegacyHttpHarness.create().logger(log).get("/x", (req, res) -> {
            req.onProgress((transferred, total) -> {
                throw upload;
            });
            res.onProgress((transferred, total) -> {
                throw answer;
            });
            assertEquals(-1, req.bodyStream().read());
            res.send("ok");
        });
        assertEquals("ok", app.send("GET", "/x").text());
        assertEquals(new HashSet<Throwable>(Arrays.asList(upload, answer)), new HashSet<>(log.errors));
    }

    @Test
    public void FR_HTTP_040_AC7_anInterruptedListenerKeepsTheInterruptOfItsThread() { // FR-HTTP-040 AC-7
        InterruptedException failure = new InterruptedException("listener");
        TransferProgress progress = new TransferProgress((transferred, total) -> {
            throw failure;
        }, -1, new FakeTransferTime(), new SafeLogger(log));
        progress.call(1);
        assertTrue(Thread.interrupted());
        assertEquals(Collections.<Throwable>singletonList(failure), log.errors);
    }
}
