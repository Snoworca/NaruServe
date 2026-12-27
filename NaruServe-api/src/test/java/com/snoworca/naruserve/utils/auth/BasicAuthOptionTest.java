package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.utils.auth.apikey.InMemoryApiKeyStore;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** {@code Auth.Builder.basicAuth(prefixes)}: what the setting covers and what {@code build()} refuses (IR-APIKEY-006). */
public class BasicAuthOptionTest {

    private static Auth.Builder builder() {
        return Auth.builder(AuthTestSupport.SECRET).hashIterations(1000).logger(new RecordingLogger());
    }

    private static Auth.Builder keyed() {
        return builder().apiKeys(new InMemoryApiKeyStore());
    }

    /** The violations of {@code b} that name {@code .basicAuth}. */
    private static List<String> refused(Auth.Builder b) {
        List<String> out = new ArrayList<>();
        try {
            b.build();
            fail("build() accepted the setting");
        } catch (AuthConfigException e) {
            for (String v : e.getViolations()) {
                if (v.contains(".basicAuth")) {
                    out.add(v);
                }
            }
            assertFalse(e.getMessage(), out.isEmpty());
        }
        return out;
    }

    // IR-APIKEY-006 AC-1: the public method takes String... and returns the same builder
    @Test
    public void IR_APIKEY_006_AC1_signature() throws Exception {
        Method m = Auth.Builder.class.getMethod("basicAuth", String[].class);
        assertTrue(m.isVarArgs());
        assertEquals(Auth.Builder.class, m.getReturnType());
        Auth.Builder b = keyed();
        assertSame(b, b.basicAuth("/dav"));
        assertNotNull(b.build());
    }

    // IR-APIKEY-006 AC-1: without the call no path accepts Basic and the answer is the one of 0.12.0
    @Test
    public void IR_APIKEY_006_AC1_offUnlessCalled() {
        W8 f = new W8();
        Wave8ApiKeysTest.Counting keys = new Wave8ApiKeysTest.Counting();
        try {
            f.start(b -> b.apiKeys(keys));
            assertFalse(f.auth.basicPaths().covers("/dav"));
            assertFalse(f.auth.basicPaths().covers("/"));
            ClientResponse r = f.get("/api/x", "Authorization", "Basic YTpi");
            assertEquals(r.text(), 401, r.status());
            assertEquals("unauthenticated", W8.code(r));
            assertEquals("Bearer, ApiKey", r.header("WWW-Authenticate"));
            assertTrue(r.text(), r.text().contains("Authorization: Bearer"));
            assertEquals(0, keys.lookups.get());
        } finally {
            f.stop();
        }
    }

    // IR-APIKEY-006 AC-2: a prefix covers itself and everything below it, and repeated calls add prefixes
    @Test
    public void IR_APIKEY_006_AC2_coverage() {
        BasicPaths one = keyed().basicAuth("/dav").build().basicPaths();
        assertTrue(one.covers("/dav"));
        assertTrue(one.covers("/dav/"));
        assertTrue(one.covers("/dav/a/b"));
        assertFalse(one.covers("/davx"));
        assertFalse(one.covers("/"));
        for (Auth.Builder b : new Auth.Builder[] {keyed().basicAuth("/dav").basicAuth("/files"),
            keyed().basicAuth("/dav", "/files")}) {
            BasicPaths both = b.build().basicPaths();
            for (String path : new String[] {"/dav", "/dav/a", "/files", "/files/a"}) {
                assertTrue(path, both.covers(path));
            }
            for (String path : new String[] {"/", "/davx", "/filesx/a", "/other"}) {
                assertFalse(path, both.covers(path));
            }
        }
    }

    // IR-APIKEY-006 AC-3: the setting without .apiKeys(store), in either order, and a call without a prefix are refused
    @Test
    public void IR_APIKEY_006_AC3_needsKeysAndAPrefix() {
        List<String> noKeys = refused(builder().basicAuth("/dav"));
        assertTrue(noKeys.toString(), noKeys.get(0).contains(".apiKeys(store)"));
        assertEquals(1, refused(keyed().basicAuth()).size());
        assertEquals(1, refused(keyed().basicAuth().basicAuth("/dav")).size());
        assertNotNull(builder().basicAuth("/dav").apiKeys(new InMemoryApiKeyStore()).build());
    }

    // IR-APIKEY-006 AC-4: every malformed prefix is a violation of build(), never an exception of basicAuth
    @Test
    public void IR_APIKEY_006_AC4_malformedPrefixes() {
        String[] bad = {null, "", "dav", "/d\u00e4v", "/dav x", "/dav?x", "/dav#x", "/dav/../x", "/dav/./x", "/..",
            "/%64av"};
        for (String prefix : bad) {
            assertEquals(String.valueOf(prefix), 1, refused(keyed().basicAuth(new String[] {prefix})).size());
        }
        assertEquals(1, refused(keyed().basicAuth((String[]) null)).size());
        List<String> all = refused(keyed().basicAuth(bad));
        assertEquals(all.toString(), bad.length, all.size());
        for (String named : new String[] {"null", "\"dav\"", "\"/dav?x\"", "\"/dav#x\"", "\"/dav/../x\"",
            "\"/%64av\""}) {
            assertTrue(named + " in " + all, all.toString().contains(named));
        }
        assertEquals(2, refused(keyed().basicAuth("dav").basicAuth("/ok", "/x?y")).size());
    }

    // IR-APIKEY-006 AC-5: a prefix at or below the auth mount or admin path is refused, / is accepted
    @Test
    public void IR_APIKEY_006_AC5_authMount() {
        for (String prefix : new String[] {"/auth", "/auth/", "/AUTH", "/auth/me", "/auth/admin", "/auth/admin/users"}) {
            assertEquals(prefix, 1, refused(keyed().basicAuth(prefix)).size());
        }
        assertEquals(1, refused(keyed().basicAuth("/api/auth").mountPath("/api/auth")).size());
        assertEquals(1, refused(keyed().basicAuth("/api/auth/admin").mountPath("/api/auth")).size());
        assertEquals("the mount written with an escape", 1,
                refused(keyed().basicAuth("/api/auth").mountPath("/api/%61uth")).size());
        assertNotNull(keyed().mountPath("/api/auth").basicAuth("/auth").build());
        assertNotNull(keyed().basicAuth("/").build());
        assertNotNull(keyed().basicAuth("/authors").build());
    }

    // IR-APIKEY-006 AC-6: a prefix whose every path is public is refused, whatever the call order
    @Test
    public void IR_APIKEY_006_AC6_publicPrefixes() {
        assertEquals(1, refused(keyed().permitPrefix("/pub").basicAuth("/pub/dav")).size());
        assertEquals(1, refused(keyed().basicAuth("/pub/").permitPrefix("/pub")).size());
        assertEquals(1, refused(keyed().protectOnly("/api").basicAuth("/dav")).size());
        assertEquals(1, refused(keyed().basicAuth("/apix").protectOnly("/api", "/v2")).size());
    }

    // IR-APIKEY-006 AC-7: a partly public prefix is accepted
    @Test
    public void IR_APIKEY_006_AC7_partlyPublicPrefixes() {
        assertNotNull(keyed().permitPrefix("/dav/public").basicAuth("/dav").build());
        for (String prefix : new String[] {"/api/dav", "/api/dav/x", "/api", "/", "/API/dav"}) {
            assertNotNull(keyed().protectOnly("/api/dav").basicAuth(prefix).build());
        }
        assertNotNull(keyed().protectOnly("/v2", "/api").basicAuth("/api/dav").build());
    }
}
