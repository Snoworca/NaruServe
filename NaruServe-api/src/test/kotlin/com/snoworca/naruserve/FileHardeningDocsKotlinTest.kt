package com.snoworca.naruserve

import com.snoworca.naruserve.testing.TestApp
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The Kotlin examples about files, uploads and default errors, compiled and run. */
class FileHardeningDocsKotlinTest {

    @get:Rule
    val folder = TemporaryFolder()

    // docs-example: multipart.md#3
    // adapted: spoolDir is a temporary folder that holds a leftover and another file
    @Test
    fun `SEC-MULTIPART-001 AC-3 leftover upload files are deleted at the start`() {
        val app = TestApp.create().app()
        val spoolDir = File(folder.root, "upload-spool")
        spoolDir.mkdirs()
        File(spoolDir, "naru-upload-1.tmp").writeText("left")
        File(spoolDir, "notes.txt").writeText("kept")
        spoolDir.listFiles { _, name -> name.startsWith("naru-upload-") }?.forEach { it.delete() }
        app.multipart { config -> config.tempDirectory(spoolDir) }
        assertArrayEquals(arrayOf("notes.txt"), spoolDir.list())
    }

    // docs-example: response.md#10
    // adapted: shared is a temporary folder
    @Test
    fun `IR-STATIC-003 AC-4 a file the request names is sent from below a root`() {
        val shared = folder.newFolder("shared")
        File(shared, "a.txt").writeText("A")
        val t = TestApp.create()
        val app = t.app()
        app.get("/shared/:name") { req, res -> res.fileFrom(shared, req.param("name")) }
        app.get("/save/:name") { req, res -> res.downloadFrom(shared, req.param("name"), "copy.bin") }
        assertEquals("A", t.send("GET", "/shared/a.txt").text())
        assertEquals("attachment; filename=\"copy.bin\"", t.send("GET", "/save/a.txt").header("Content-Disposition"))
        assertEquals(404, t.send("GET", "/shared/b.txt").status())
    }

    // docs-example: static.md#2
    // adapted: the mount is a temporary folder
    @Test
    fun `SEC-STATIC-002 AC-5 a mount of uploaded files sends pages as attachments`() {
        File(folder.root, "a.html").writeText("<p>a</p>")
        val t = TestApp.create()
        val app = t.app()
        app.staticFiles("/uploads", folder.root) { options -> options.untrustedContent(true) }
        val r = t.send("GET", "/uploads/a.html")
        assertEquals("attachment; filename=\"a.html\"", r.header("Content-Disposition"))
        assertEquals("sandbox", r.header("Content-Security-Policy"))
    }

    // docs-example: defaults.md#1
    @Test
    fun `SEC-APP-031 AC-6 errorDetails shows the exception on the page`() {
        val t = TestApp.create()
        val app = t.app()
        app.errorDetails(true)   // development only: every client sees stack traces
        app.get("/x") { _, _ -> throw IllegalStateException("inside") }
        assertTrue(t.send("GET", "/x").text().contains("java.lang.IllegalStateException: inside"))
        val other = TestApp.create().app()
        assertSame(other, other.errorDetails(true).errorDetails(false))
    }
}
