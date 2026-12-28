package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.AdapterInUseException;
import com.snoworca.naruserve.AppState;
import com.snoworca.naruserve.spi.ExchangeHandler;
import com.snoworca.naruserve.spi.HttpAdapter;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** An app whose bind is refused because another app holds the adapter never stops that adapter (FR-DX-016 AC-11). */
public class AdapterInUseTest {

    private static final class RefusingAdapter implements HttpAdapter {
        final Throwable refusal;
        final StringBuilder calls = new StringBuilder();

        RefusingAdapter(Throwable refusal) {
            this.refusal = refusal;
        }

        @Override
        public void bind(String host, int port, ExchangeHandler handler) {
            calls.append("bind ");
            if (refusal instanceof Error) {
                throw (Error) refusal;
            }
            throw (RuntimeException) refusal;
        }

        @Override
        public int boundPort() {
            return 1234;
        }

        @Override
        public void stop(long timeout, TimeUnit unit) {
            calls.append("stop ");
        }

        @Override
        public void release() {
            calls.append("release ");
        }
    }

    private static String callsOfAFailedListen(Throwable refusal) {
        RefusingAdapter adapter = new RefusingAdapter(refusal);
        DefaultRestApp app = new DefaultRestApp(adapter, new StubJsonCodec(), new RecordingLogger());
        try {
            app.listen(0);
        } catch (Throwable e) {
            assertSame(refusal, e);
            assertEquals(AppState.TERMINATED, app.state());
            return adapter.calls.toString();
        }
        throw new AssertionError("the refusal was swallowed");
    }

    // FR-DX-016 AC-11
    @Test
    public void FR_DX_016_AC11_anAdapterInUseIsNeitherStoppedNorReleased() {
        assertEquals("bind ", callsOfAFailedListen(new AdapterInUseException("in use")));
    }

    // FR-DX-016 AC-11
    @Test
    public void FR_DX_016_AC11_anyOtherFailureOfBindStillStopsAndReleasesTheAdapter() {
        assertEquals("bind stop release ", callsOfAFailedListen(new IllegalStateException("half bound")));
        assertEquals("bind stop release ", callsOfAFailedListen(new OutOfMemoryError("no native thread")));
    }

    // FR-DX-016 AC-11
    @Test
    public void FR_DX_016_AC11_theExceptionIsAnIllegalStateExceptionForExistingCallers() {
        IllegalStateException e = new AdapterInUseException("in use");
        assertTrue(e.getMessage().equals("in use"));
    }
}
