package com.snoworca.naruserve.utils.auth

import com.snoworca.naruserve.testing.TestApp
import com.snoworca.naruserve.utils.auth.apikey.InMemoryApiKeyStore
import com.snoworca.naruserve.utils.auth.rbac.RolePolicy
import com.snoworca.naruserve.utils.auth.testing.AuthTesting
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

/** `basicAuth` from Kotlin, compiled and run, with the example of the auth guide (OPS-AUTH-035). */
class BasicAuthKotlinTest {

    /** Stands in for the JVM environment, so that the example runs word for word with a test secret. */
    private object System {
        fun getenv(name: String): String = if (name == "JWT_SECRET") AuthTestSupport.SECRET else error(name)
    }

    private fun basic(user: String, password: String): String =
        "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())

    /** Runs an app with the Basic paths [configure] names; the statuses of a Basic GET on each of [paths]. */
    private fun statuses(vararg paths: String, configure: Auth.Builder.() -> Auth.Builder): List<Int> {
        val auth = AuthTestAccess.fastBuilder(AuthTestSupport.SECRET).apiKeys(InMemoryApiKeyStore()).configure().build()
        val t = TestApp.create()
        t.app().use(auth)
        t.app().get("/*path") { req, res -> res.send(auth.user(req).username) }
        val kim = auth.users().create("kim", "kim-password-1".toCharArray())
        val credential = basic("kim", AuthTesting.apiKeyFor(auth, kim.id!!, "files:read"))
        return paths.map { path ->
            val r = t.send("GET", path, "Authorization", credential)
            if (r.status() == 200) assertEquals("kim", r.text())
            r.status()
        }
    }

    // OPS-AUTH-035 AC-6: one prefix
    @Test
    fun `OPS-AUTH-035 AC-6 one Basic prefix`() {
        assertEquals(listOf(200, 401, 401), statuses("/dav/a", "/files/a", "/other") { basicAuth("/dav") })
    }

    // OPS-AUTH-035 AC-6: two prefixes in one call
    @Test
    fun `OPS-AUTH-035 AC-6 two Basic prefixes`() {
        assertEquals(listOf(200, 200, 401), statuses("/dav/a", "/files/a", "/other") { basicAuth("/dav", "/files") })
    }

    // OPS-AUTH-035 AC-5: the documented app serves cookie pages and a Basic path
    @Test
    fun `OPS-AUTH-035 AC-5 cookie pages and a Basic path`() {
        // docs-example: auth.md#59
        val auth = Auth.builder(System.getenv("JWT_SECRET"))
            .roles(RolePolicy.builder().role("member", "files:read", "files:write").build())
            .transport(TokenTransport.COOKIE)
            .apiKeys(InMemoryApiKeyStore())
            .basicAuth("/dav")
            .build()
        val t = TestApp.create()
        val app = t.app()
        app.use(auth)
        app.get("/api/files") { req, res -> res.send("page of ${auth.user(req).username}") }
        app.get("/dav/*path", auth.require("files:read")) { req, res -> res.send("drive of ${auth.user(req).username}") }
        app.put("/dav/*path", auth.require("files:write")) { _, res -> res.status(201).send("stored") }
        val kim = auth.users().create("kim", "kim-password-1".toCharArray(), "member")
        val key = auth.apiKeys().issue(kim.id!!, "drive", null, "files:read", "files:write").plainKey

        val drive = basic("kim", key)
        val cookie = "naru_at=" + AuthTesting.tokenForUserId(auth, kim.id!!)
        assertEquals("page of kim", t.send("GET", "/api/files", "Cookie", cookie).text())
        assertEquals("drive of kim", t.send("GET", "/dav/report.txt", "Authorization", drive).text())
        assertEquals(201, t.send("PUT", "/dav/report.txt", "Authorization", drive).status())
        assertEquals(401, t.send("GET", "/api/files", "Authorization", drive).status())
        assertEquals(401, t.send("GET", "/dav/report.txt", "Authorization", basic("kim", "kim-password-1")).status())
        assertEquals(400, t.send("GET", "/dav/report.txt", "Authorization", drive, "Cookie", cookie).status())
    }
}
