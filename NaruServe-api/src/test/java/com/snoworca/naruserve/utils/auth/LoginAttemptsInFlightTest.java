package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.utils.auth.internal.LoginLimits;
import com.snoworca.naruserve.utils.auth.spi.ForwardingLoginThrottle;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Test;

/** Password logins sent at the same time stay within the login limits (SEC-FLOW-020). */
public class LoginAttemptsInFlightTest {

    private final W8 f = new W8();
    private final Wave12TokenTest.Gate gate = new Wave12TokenTest.Gate();
    private final ExecutorService clients = Executors.newCachedThreadPool();

    @After
    public void stop() {
        clients.shutdownNow();
        f.stop();
    }

    private void start(int slots) throws Exception {
        f.user("alice", W8.PW);
        f.start(b -> b.passwordHasher(gate).hashConcurrency(slots));
    }

    /** Sends {@code n} wrong passwords at once while the hasher is held; the answers after it was opened. */
    private List<ClientResponse> wrongAtOnce(int n, int expected) throws Exception {
        gate.close();
        List<Future<ClientResponse>> sent = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            sent.add(clients.submit(() -> f.post("/auth/login", W8.login("alice", "wrong password!"))));
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        int done = 0;
        while (done < n - expected && System.nanoTime() < end) {
            Thread.sleep(5);
            done = 0;
            for (Future<ClientResponse> s : sent) {
                done += s.isDone() ? 1 : 0;
            }
        }
        gate.hold.countDown();
        List<ClientResponse> out = new ArrayList<>();
        for (Future<ClientResponse> s : sent) {
            out.add(s.get(30, TimeUnit.SECONDS));
        }
        return out;
    }

    // SEC-FLOW-020 AC-6: guesses sent at once with one device token from many addresses
    @Test(timeout = 60_000)
    public void SEC_FLOW_020_AC6_parallelGuessesWithOneDeviceTokenStayWithinItsLimit() throws Exception {
        f.proxied = true;
        start(32);
        String device = (String) f.loginBody("alice", W8.PW, "X-Forwarded-For", "192.0.2.200").get("deviceToken");
        gate.close();
        List<Future<ClientResponse>> sent = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String ip = "192.0.2." + (i + 1);
            sent.add(clients.submit(() -> f.post("/auth/login", W8.login("alice", "wrong password!"),
                    "X-Forwarded-For", ip, "Naru-Device", device)));
        }
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (answered(sent).size() < 15 && System.nanoTime() < end) {
            Thread.sleep(5);
        }
        gate.hold.countDown();
        List<ClientResponse> all = new ArrayList<>();
        for (Future<ClientResponse> s : sent) {
            all.add(s.get(30, TimeUnit.SECONDS));
        }
        assertEquals(5, gate.computations.get());
        assertEquals(5, count(all, 401));
        assertEquals(15, count(all, 429));
    }

    private static int count(List<ClientResponse> all, int status) {
        int n = 0;
        for (ClientResponse r : all) {
            n += r.status() == status ? 1 : 0;
        }
        return n;
    }

    // SEC-FLOW-020 AC-1: of 20 wrong passwords at once, 5 are checked and the others are 429 with Retry-After
    @Test(timeout = 60_000)
    public void SEC_FLOW_020_AC1_parallelGuessesStayWithinTheLimit() throws Exception {
        start(8);
        List<ClientResponse> all = wrongAtOnce(20, 5);
        assertEquals(5, gate.computations.get());
        assertEquals(5, count(all, 401));
        assertEquals(15, count(all, 429));
        for (ClientResponse r : all) {
            if (r.status() == 429) {
                assertEquals("too_many_attempts", W8.code(r));
                assertNotNull(r.header("Retry-After"));
            }
        }
        assertEquals(429, f.post("/auth/login", W8.login("alice", W8.PW)).status());
    }

    // SEC-FLOW-020 AC-2: counted failures and attempts in flight add up
    // SEC-FLOW-020 AC-3: refused only because of attempts in flight -> Retry-After 1, and the user signs in afterwards
    @Test(timeout = 60_000)
    public void SEC_FLOW_020_AC2_AC3_countedFailuresAndAttemptsInFlightAddUp() throws Exception {
        start(8);
        for (int i = 0; i < 3; i++) {
            assertEquals(401, f.post("/auth/login", W8.login("alice", "wrong password!")).status());
        }
        List<ClientResponse> all = wrongAtOnce(10, 2);
        assertEquals(2, gate.computations.get());
        assertEquals(8, count(all, 429));
        for (ClientResponse r : all) {
            assertTrue(r.status() == 401 || "1".equals(r.header("Retry-After")));
        }
        f.clock.addAndGet(LoginLimits.WINDOW_MILLIS);
        gate.close();
        List<Future<ClientResponse>> good = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            good.add(clients.submit(() -> f.post("/auth/login", W8.login("alice", W8.PW))));
        }
        while (count(answered(good), 429) < 1) {
            Thread.sleep(5);
        }
        gate.hold.countDown();
        for (Future<ClientResponse> g : good) {
            g.get(30, TimeUnit.SECONDS);
        }
        assertEquals(5, count(answered(good), 200));
        assertEquals(200, f.post("/auth/login", W8.login("alice", W8.PW)).status());
    }

    private static List<ClientResponse> answered(List<Future<ClientResponse>> sent) throws Exception {
        List<ClientResponse> out = new ArrayList<>();
        for (Future<ClientResponse> s : sent) {
            if (s.isDone()) {
                out.add(s.get());
            }
        }
        return out;
    }

    // SEC-FLOW-020 AC-2: the IP and the user-only key count the same way at their own limits
    @Test
    public void SEC_FLOW_020_AC2_everyKeyCountsAttemptsInFlight() throws Exception {
        LoginLimits limits = new LoginLimits(InMemoryLoginThrottle.builder().build());
        List<LoginLimits.Attempt> open = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            limits.recordFailure("admin", "192.0.2." + i, false);
        }
        assertEquals(0L, begin(limits, open).userWait("admin"));
        assertEquals(1000L, begin(limits, open).userWait("admin"));
        for (int i = 0; i < 20; i++) {
            assertEquals("attempt " + i, 0L, begin(limits, open).ipWait("198.51.100.7"));
        }
        assertEquals(1000L, begin(limits, open).ipWait("198.51.100.7"));
        for (LoginLimits.Attempt a : open) {
            a.release();
            a.release(); // releasing twice is harmless
        }
        assertEquals(0L, begin(limits, open).userWait("admin"));
        assertEquals(0L, begin(limits, open).ipWait("198.51.100.7"));
    }

    private static LoginLimits.Attempt begin(LoginLimits limits, List<LoginLimits.Attempt> open) {
        LoginLimits.Attempt a = limits.begin();
        open.add(a);
        return a;
    }

    // SEC-FLOW-020 AC-4: a success, a failure, a full queue and a throwing throttle all release the reservation
    @Test(timeout = 60_000)
    public void SEC_FLOW_020_AC4_everyEndReleases() throws Exception {
        f.user("alice", W8.PW);
        class Down extends ForwardingLoginThrottle {
            volatile boolean down;

            Down() {
                super(InMemoryLoginThrottle.builder().timeSource(f.clock::get).build());
            }

            @Override
            public long retryAfter(String key, int max, long windowMillis) throws Exception {
                if (down) {
                    throw new java.sql.SQLException("throttle down");
                }
                return super.retryAfter(key, max, windowMillis);
            }
        }
        Down throttle = new Down();
        f.start(b -> b.loginThrottle(throttle).passwordHasher(gate).hashConcurrency(1));
        for (int i = 0; i < 12; i++) {
            assertEquals("success " + i, 200, f.post("/auth/login", W8.login("alice", W8.PW)).status());
        }
        throttle.down = true;
        for (int i = 0; i < 12; i++) {
            assertEquals("down " + i, 503, f.post("/auth/login", W8.login("alice", W8.PW)).status());
        }
        throttle.down = false;
        assertEquals(200, f.post("/auth/login", W8.login("alice", W8.PW)).status());
        for (int i = 0; i < 5; i++) {
            assertEquals("failure " + i, 401, f.post("/auth/login", W8.login("alice", "wrong password!")).status());
        }
        f.clock.addAndGet(LoginLimits.WINDOW_MILLIS);
        assertEquals(200, f.post("/auth/login", W8.login("alice", W8.PW)).status());
        f.auth.hashSlots().shutdown(); // every submit is refused now
        for (int i = 0; i < 7; i++) {
            assertEquals("no slot " + i, 503, f.post("/auth/login", W8.login("alice", W8.PW)).status());
        }
    }

    // SEC-FLOW-020 AC-5: a trusted device reserves only the (user, IP) key, and a throttle with its own limits still
    // bounds the attempts in flight
    @Test
    public void SEC_FLOW_020_AC5_ownLimitsStillBoundTheAttemptsInFlight() throws Exception {
        LoginLimits limits = new LoginLimits(new com.snoworca.naruserve.utils.auth.spi.LoginThrottle() {
            @Override
            public long retryAfter(String key) {
                return 0;
            }

            @Override
            public long recordFailure(String key) {
                return 0;
            }

            @Override
            public void reset(String key) {
            }
        });
        List<LoginLimits.Attempt> open = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            assertEquals(0L, begin(limits, open).userIpWait("alice", "192.0.2.1"));
        }
        assertEquals(1000L, begin(limits, open).userIpWait("alice", "192.0.2.1"));
        assertEquals("the other keys are free", 0L, begin(limits, open).userWait("alice"));
        assertEquals(0L, begin(limits, open).ipWait("192.0.2.1"));
    }
}
