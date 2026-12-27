package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.AppState;
import com.snoworca.naruserve.spi.AdapterInUseException;
import com.snoworca.naruserve.spi.ExchangeHandler;
import com.snoworca.naruserve.spi.HttpAdapter;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** An app whose bind is refused because another app holds the adapter never stops that adapter (FR-DX-016 AC-11). */
public class AdapterInUseTest {

    private static final class RefusingAdapter implements HttpAdapter {
        final RuntimeException refusal;
        final StringBuilder calls = new StringBuilder();

        RefusingAdapter(RuntimeException refusal) {
            this.refusal = refusal;
        }

        @Override
        public void bind(String host, int port, ExchangeHandler handler) {
            calls.append("bind ");
            throw refusal;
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

    private static String callsOfAFailedListen(RuntimeException refusal) {
        RefusingAdapter adapter = new RefusingAdapter(refusal);
        DefaultRestApp app = new DefaultRestApp(adapter, new StubJsonCodec(), new RecordingLogger());
        try {
            app.listen(0);
            fail("the refusal was swallowed");
        } catch (RuntimeException e) {
            assertSame(refusal, e);
        }
        assertEquals(AppState.TERMINATED, app.state());
        return adapter.calls.toString();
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
    }

    // FR-DX-016 AC-11
    @Test
    public void FR_DX_016_AC11_theExceptionIsAnIllegalStateExceptionForExistingCallers() {
        IllegalStateException e = new AdapterInUseException("in use");
        assertTrue(e.getMessage().equals("in use"));
    }
}
