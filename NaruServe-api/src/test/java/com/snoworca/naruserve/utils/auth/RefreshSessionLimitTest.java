package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.utils.auth.spi.RefreshRecord;
import com.snoworca.naruserve.utils.auth.spi.RefreshTokenStore;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** How many live refresh sessions one user keeps in the built-in stores (SEC-TOKEN-010). */
public class RefreshSessionLimitTest {

    private static final long DAY = 86_400_000L;
    private static final String HASH = "5e884898da28047151d0e56f8dc6292773603d0d6aabbdd62a11ef721d1542d8";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final W8 f = new W8();

    @After
    public void stop() {
        f.stop();
    }

    private FileRefreshTokenStore file(long maxBytes) throws Exception {
        return new FileRefreshTokenStore(new File(tmp.getRoot(), "rt-" + System.nanoTime() + ".json"), maxBytes,
                new RecordingLogger());
    }

    private static RefreshRecord record(String user, String family, int n, long at) {
        return RefreshRecord.builder().tokenId(family + "-" + n).familyId(family).userId(user).tokenHash(HASH)
                .createdAt(at).expiresAt(at + DAY).build();
    }

    private static void rotate(RefreshTokenStore s, String user, String family, int from, long at) throws Exception {
        assertEquals(true, s.markUsed(family + "-" + from, at));
        s.save(record(user, family, from + 1, at));
    }

    // SEC-TOKEN-010 AC-1: the 51st sign-in ends the first session and only that one
    @Test
    public void SEC_TOKEN_010_AC1_theOldestSessionEnds() throws Exception {
        f.user("alice", W8.PW);
        for (RefreshTokenStore store : new RefreshTokenStore[] {file(8 << 20), new InMemoryRefreshTokenStore()}) {
            f.start(b -> b.refreshTokens(store));
            List<String> tokens = new ArrayList<>();
            for (int i = 0; i < 51; i++) {
                f.clock.incrementAndGet();
                tokens.add((String) f.loginBody("alice", W8.PW).get("refreshToken"));
            }
            int live = 0;
            for (int i = 0; i < tokens.size(); i++) {
                ClientResponse r = f.post("/auth/refresh", "{\"refreshToken\":\"" + tokens.get(i) + "\"}");
                assertEquals("session " + i, i == 0 ? 401 : 200, r.status());
                live += r.status() == 200 ? 1 : 0;
            }
            assertEquals(50, live);
            f.stop();
        }
    }

    // SEC-TOKEN-010 AC-2: the session whose newest record is the oldest ends, not the one that signed in first
    @Test
    public void SEC_TOKEN_010_AC2_aRefreshedSessionIsKept() throws Exception {
        for (RefreshTokenStore s : new RefreshTokenStore[] {file(8 << 20).maxSessionsPerUser(3),
            new InMemoryRefreshTokenStore().maxSessionsPerUser(3)}) {
            s.save(record("u", "a", 0, 1));
            s.save(record("u", "b", 0, 2));
            s.save(record("u", "c", 0, 3));
            rotate(s, "u", "a", 0, 4);
            s.save(record("u", "d", 0, 5));
            assertNull(s.find("b-0"));
            assertNotNull(s.find("a-1"));
            assertNotNull(s.find("c-0"));
            assertNotNull(s.find("d-0"));
        }
    }

    // SEC-TOKEN-010 AC-3: one user signing in 200 times does not fill the file for another user
    @Test
    public void SEC_TOKEN_010_AC3_oneUserDoesNotBlockAnother() throws Exception {
        FileRefreshTokenStore s = file(40 * 1024);
        s.save(record("owner", "home", 0, 1));
        for (int i = 0; i < 200; i++) {
            s.save(record("guest", "g" + i, 0, 10 + i));
            rotate(s, "guest", "g" + i, 0, 10 + i);
        }
        s.save(record("owner", "phone", 0, 500));
        rotate(s, "owner", "phone", 0, 501);
        rotate(s, "owner", "home", 0, 502);
        assertNotNull(s.find("home-1"));
        assertNotNull(s.find("phone-1"));
    }

    // SEC-TOKEN-010 AC-4: a refresh ends no session, and revoked or expired families do not count
    @Test
    public void SEC_TOKEN_010_AC4_onlyLiveSessionsCount() throws Exception {
        for (RefreshTokenStore s : new RefreshTokenStore[] {file(8 << 20).maxSessionsPerUser(2),
            new InMemoryRefreshTokenStore().maxSessionsPerUser(2)}) {
            s.save(record("u", "a", 0, 1));
            s.save(record("u", "b", 0, 2));
            for (int i = 0; i < 5; i++) {
                rotate(s, "u", "b", i, 3 + i);
            }
            assertNotNull(s.find("a-0"));
            s.revokeFamily("b");
            s.save(record("u", "c", 0, 20));
            assertNotNull(s.find("a-0"));
            s.save(record("u", "d", 0, DAY + 1)); // a has expired by then
            assertNotNull(s.find("c-0"));
            assertNotNull(s.find("d-0"));
        }
    }

    // SEC-TOKEN-010 AC-5: the limit is configurable, below 1 is refused, and an SPI-only store has none
    @Test
    public void SEC_TOKEN_010_AC5_theLimitIsConfigurable() throws Exception {
        FileRefreshTokenStore file = file(8 << 20);
        InMemoryRefreshTokenStore memory = new InMemoryRefreshTokenStore();
        for (int bad : new int[] {0, -1}) {
            try {
                file.maxSessionsPerUser(bad);
                fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // refused
            }
            try {
                memory.maxSessionsPerUser(bad);
                fail("accepted " + bad);
            } catch (IllegalArgumentException expected) {
                // refused
            }
        }
        RefreshTokenStore own = new AppStores().refreshTokens();
        for (RefreshTokenStore s : new RefreshTokenStore[] {file.maxSessionsPerUser(70), memory.maxSessionsPerUser(70),
            own}) {
            for (int i = 0; i < 70; i++) {
                s.save(record("u", "f" + i, 0, 1 + i));
            }
            assertNotNull(s.find("f0-0"));
            s.save(record("u", "last", 0, 100));
            assertEquals(s == own, s.find("f0-0") != null);
        }
    }

    // SEC-TOKEN-010 AC-6: a session refreshed for long keeps its 32 most recently used records in memory too
    @Test
    public void SEC_TOKEN_010_AC6_aLongSessionDoesNotGrow() throws Exception {
        InMemoryRefreshTokenStore s = new InMemoryRefreshTokenStore();
        s.save(record("u", "a", 0, 1));
        for (int i = 0; i < 100; i++) {
            rotate(s, "u", "a", i, 2 + i);
        }
        assertNull(s.find("a-67"));
        assertNotNull(s.find("a-68"));
        assertNotNull(s.find("a-100"));
    }

    // SEC-TOKEN-010 AC-7: signing in and out does not grow a store
    @Test
    public void SEC_TOKEN_010_AC7_endedSessionsLeaveTheStore() throws Exception {
        for (RefreshTokenStore s : new RefreshTokenStore[] {file(8 << 20), new InMemoryRefreshTokenStore()}) {
            for (int i = 0; i < 100; i++) {
                s.save(record("u", "f" + i, 0, i));
                assertEquals(1, s.revokeFamily("f" + i));
            }
            s.save(record("u", "live", 0, 200));
            for (int i = 0; i < 100; i++) {
                assertNull(s.find("f" + i + "-0"));
            }
            assertNotNull(s.find("live-0"));
        }
    }
}
