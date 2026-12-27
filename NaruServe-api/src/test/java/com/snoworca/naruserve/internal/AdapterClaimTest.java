package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.AppStartException;
import com.snoworca.naruserve.AppState;
import com.snoworca.naruserve.spi.ExchangeHandler;
import com.snoworca.naruserve.spi.HttpAdapter;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** One adapter serves one app at a time; an app that is refused never touches the adapter (FR-DX-016 AC-11). */
public class AdapterClaimTest {

    /** Accepts any number of binds, so only the core can refuse the second app. */
    private static class CountingAdapter implements HttpAdapter {
        final AtomicInteger binds = new AtomicInteger();
        final AtomicInteger stops = new AtomicInteger();
        final AtomicInteger releases = new AtomicInteger();

        @Override
        public void bind(String host, int port, ExchangeHandler handler) throws IOException {
            binds.incrementAndGet();
        }

        @Override
        public int boundPort() {
            return 1234;
        }

        @Override
        public void stop(long timeout, TimeUnit unit) {
            stops.incrementAndGet();
        }

        @Override
        public void release() {
            releases.incrementAndGet();
        }

        // Two adapters are the same one only by identity.
        @Override
        public boolean equals(Object o) {
            return o instanceof CountingAdapter;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    private static DefaultRestApp app(HttpAdapter adapter) {
        return new DefaultRestApp(adapter, new StubJsonCodec(), new RecordingLogger());
    }

    private static void assertRefused(DefaultRestApp app) {
        try {
            app.listen(0);
            fail("an adapter in use was accepted");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("already serves another app"));
        }
        assertEquals(AppState.TERMINATED, app.state());
    }

    // FR-DX-016 AC-11
    @Test
    public void FR_DX_016_AC11_theRefusedAppCallsNeitherBindNorStopNorRelease() {
        CountingAdapter adapter = new CountingAdapter();
        DefaultRestApp first = app(adapter);
        first.listen(0);
        assertRefused(app(adapter));
        assertEquals("1 0 0", adapter.binds + " " + adapter.stops + " " + adapter.releases);
        assertEquals(AppState.RUNNING, first.state());
        first.shutdown(1, TimeUnit.SECONDS);
        assertEquals("1 1 1", adapter.binds + " " + adapter.stops + " " + adapter.releases);
    }

    // FR-DX-016 AC-11: the first app is still inside bind
    @Test(timeout = 20000)
    public void FR_DX_016_AC11_anAppIsRefusedWhileAnotherOneIsStillBinding() throws Exception {
        CountDownLatch binding = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        CountingAdapter adapter = new CountingAdapter() {
            @Override
            public void bind(String host, int port, ExchangeHandler handler) throws IOException {
                super.bind(host, port, handler);
                binding.countDown();
                try {
                    go.await();
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
        };
        DefaultRestApp first = app(adapter);
        Thread t = new Thread(() -> first.listen(0));
        t.start();
        try {
            assertTrue(binding.await(10, TimeUnit.SECONDS));
            assertRefused(app(adapter));
        } finally {
            go.countDown();
        }
        t.join();
        assertEquals(AppState.RUNNING, first.state());
        assertEquals("1 0 0", adapter.binds + " " + adapter.stops + " " + adapter.releases);
        first.shutdown(1, TimeUnit.SECONDS);
    }

    // FR-DX-016 AC-11: identity, not equals, decides
    @Test
    public void FR_DX_016_AC11_twoEqualAdaptersServeTwoApps() {
        DefaultRestApp first = app(new CountingAdapter());
        DefaultRestApp second = app(new CountingAdapter());
        first.listen(0);
        second.listen(0);
        assertEquals(AppState.RUNNING, second.state());
        first.shutdown(1, TimeUnit.SECONDS);
        second.shutdown(1, TimeUnit.SECONDS);
    }

    // FR-DX-016 AC-11: a stopped app and a failed bind give the adapter back; the adapter itself decides on reuse
    @Test
    public void FR_DX_016_AC11_theAdapterIsFreeAgainAfterShutdownAndAfterAFailedBind() {
        AtomicInteger failures = new AtomicInteger(1);
        CountingAdapter adapter = new CountingAdapter() {
            @Override
            public void bind(String host, int port, ExchangeHandler handler) throws IOException {
                super.bind(host, port, handler);
                if (failures.getAndDecrement() > 0) {
                    throw new IOException("busy");
                }
            }
        };
        try {
            app(adapter).listen(0);
            fail("the failed bind was swallowed");
        } catch (AppStartException e) {
            assertNotNull(e.getCause());
        }
        assertEquals("1 1 1", adapter.binds + " " + adapter.stops + " " + adapter.releases);
        for (int i = 0; i < 2; i++) {
            DefaultRestApp app = app(adapter);
            app.listen(0);
            assertEquals(AppState.RUNNING, app.state());
            app.shutdown(1, TimeUnit.SECONDS);
        }
    }
}
