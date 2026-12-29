package com.snoworca.naruserve

import com.snoworca.naruserve.testing.TestApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ExactPathMiddleware] is a SAM type that Kotlin passes to `use` like any other middleware. */
// @req SEC-ROUTE-001
class ExactPathMiddlewareKotlinTest {

    // SEC-ROUTE-001 AC-6
    @Test
    fun aLambdaAnswersForTheRawPathOnly() {
        val app = TestApp.create()
        val exact: Middleware = ExactPathMiddleware { req, res, _ -> res.send("exact " + req.path()) }
        assertTrue(exact is ExactPathMiddleware)
        app.app().use("/api", exact)
        app.app().use("/api") { _, res, next ->
            res.header("X-Guard", "ran")
            next.run()
        }

        assertEquals("exact /x", app.send("GET", "/api/x").text())
        val other = app.send("GET", "/%61pi/x")
        assertEquals(404, other.status())
        assertEquals("ran", other.header("X-Guard"))
    }
}
