package com.kotobalens

import com.kotobalens.data.TextFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class TextFilesTest {
    private fun temp(text: String) = File.createTempFile("kotoba", ".jsonl").apply { writeText(text) }

    @Test fun tailGivesTheLastLines() {
        val f = temp((1..1000).joinToString("") { "line $it\n" })
        try {
            assertEquals(listOf("line 998", "line 999", "line 1000"), TextFiles.tailLines(f, 3))
            assertEquals(1000, TextFiles.tailLines(f, 5000).size)
            assertEquals("line 1", TextFiles.tailLines(f, 5000).first())
        } finally { f.delete() }
    }

    @Test fun tailWithoutFinalNewlineAndMultibyteText() {
        val f = temp("一行目\n二行目\n三行目")
        try { assertEquals(listOf("二行目", "三行目"), TextFiles.tailLines(f, 2)) } finally { f.delete() }
    }

    @Test fun tailOfEmptyOrMissingFile() {
        val f = temp("")
        try { assertEquals(emptyList<String>(), TextFiles.tailLines(f, 3)) } finally { f.delete() }
        assertEquals(emptyList<String>(), TextFiles.tailLines(File("/nonexistent/x"), 3))
    }

    @Test fun tailStopsAtTheByteLimitWithoutAFragment() {
        val f = temp((1..100).joinToString("") { "%05d\n".format(it) })   // 6 bytes a line
        try {
            val got = TextFiles.tailLines(f, 50, maxBytes = 21)    // 3.5 lines' worth
            assertEquals(listOf("00098", "00099", "00100"), got)
        } finally { f.delete() }
    }

    @Test fun atomicWriteReplacesAndLeavesNoTempFile() {
        val f = temp("old")
        try {
            TextFiles.writeAtomically(f, "new")
            assertEquals("new", f.readText())
            assertFalse(File(f.parentFile, f.name + ".tmp").exists())
        } finally { f.delete() }
    }
}
