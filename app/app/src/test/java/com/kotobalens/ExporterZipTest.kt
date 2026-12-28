package com.kotobalens

import com.kotobalens.data.Exporter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class ExporterZipTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Two photos from the same second used to end the export with "duplicate entry". */
    @Test fun photosFromTheSameSecondAreAllInTheZip() {
        val t = 1_766_800_000_000L
        val photos = listOf(t, t + 10, t + 999, t + 1000).mapIndexed { i, at -> tmp.newFile("$i.jpg").apply { writeBytes(byteArrayOf(i.toByte())) } to at }
        val out = ByteArrayOutputStream(); var told = 0
        Exporter.writeZip(out, photos, emptyList()) { told = it }
        val got = ArrayList<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { z -> while (true) { val e = z.nextEntry ?: break; got += e.name to z.readBytes() } }
        assertEquals(4, got.map { it.first }.toSet().size); assertEquals(4, told)
        got.forEachIndexed { i, (_, b) -> assertArrayEquals(byteArrayOf(i.toByte()), b) }
    }
}
