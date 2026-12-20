package com.kotobalens

import com.kotobalens.data.Exporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/** A public export is published only when complete; anything else removes the partial file. */
class ExporterTest {
    private class Fake(private val failCommit: Boolean = false) : Exporter.Pending<String> {
        val data = ByteArrayOutputStream()
        var closed = false; var committed = false; var aborted = false
        override val out: OutputStream = object : OutputStream() {
            override fun write(b: Int) = data.write(b)
            override fun close() { closed = true }
        }
        override fun commit(): String {
            assertTrue("published before the file was closed", closed)
            if (failCommit) throw IOException("publish failed")
            committed = true; return "content://x"
        }
        override fun abort() { aborted = true }
    }

    @Test fun completeWriteIsPublished() {
        val p = Fake()
        val (uri, n) = Exporter.writeAtomically(p) { it.write(byteArrayOf(1, 2, 3)); 3 }
        assertEquals("content://x", uri); assertEquals(3, n)
        assertTrue(p.committed); assertFalse(p.aborted); assertEquals(3, p.data.size())
    }

    @Test fun failedWriteIsRemovedNotPublished() {
        val p = Fake()
        try { Exporter.writeAtomically(p) { it.write(1); throw IOException("disk full") }; fail() } catch (_: IOException) {}
        assertFalse(p.committed); assertTrue(p.aborted); assertTrue(p.closed)
    }

    @Test fun cancelledWriteIsRemoved() {
        val p = Fake()
        try { Exporter.writeAtomically(p) { throw InterruptedException() }; fail() } catch (_: InterruptedException) {}
        assertTrue(p.aborted)
    }

    @Test fun failedPublishIsRemoved() {
        val p = Fake(failCommit = true)
        try { Exporter.writeAtomically(p) { it.write(1) }; fail() } catch (_: IOException) {}
        assertTrue(p.aborted)
    }
}
