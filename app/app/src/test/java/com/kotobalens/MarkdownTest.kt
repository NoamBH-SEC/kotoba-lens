package com.kotobalens

import com.kotobalens.ui.Md
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    // The summary from the bug report, as Gemini wrote it
    private val summary = "It appears you spent your evening working at your desk.\n" +
        "You ended your day troubleshooting.\n\n" +
        "**Things to remember:**\n" +
        "* **Technical issue:** Your top monitor shows a boot message.\n" +
        "* **Workspace:** You have a standing desk."

    @Test fun summaryBecomesParagraphHeadingAndList() {
        val b = Md.blocks(summary)
        assertEquals(4, b.size)
        assertEquals("It appears you spent your evening working at your desk. You ended your day troubleshooting.",
            (b[0] as Md.Block.Para).text)
        assertEquals("Things to remember:", (b[1] as Md.Block.Heading).text)
        val item = b[2] as Md.Block.Item
        assertEquals("•", item.marker)
        assertEquals("**Technical issue:** Your top monitor shows a boot message.", item.text)
        assertTrue(b[3] is Md.Block.Item)
    }

    @Test fun boldAndItalicLoseTheirStars() {
        val s = Md.inline("**Technical issue:** a *very* odd __thing__ and `code`")
        assertEquals("Technical issue: a very odd thing and code", s.text)
        assertEquals(3, s.spanStyles.size)
    }

    @Test fun plainStarsAndUnderscoresStay() {
        assertEquals("2 * 3 = 6, snake_case_name, a*b", Md.inline("2 * 3 = 6, snake_case_name, a*b").text)
        assertEquals("**unclosed", Md.inline("**unclosed").text)
    }

    @Test fun headingsNumbersAndWrappedItems() {
        val b = Md.blocks("## Words\n1. 机 (つくえ) desk\n   on two lines\n2) 画面\n- a\n  - nested")
        assertEquals("Words", (b[0] as Md.Block.Heading).text)
        assertEquals("1.", (b[1] as Md.Block.Item).marker)
        assertEquals("机 (つくえ) desk on two lines", (b[1] as Md.Block.Item).text)
        assertEquals("2)", (b[2] as Md.Block.Item).marker)
        assertEquals(1, (b[4] as Md.Block.Item).depth)
    }

    @Test fun lineWithTwoBoldPartsIsNotAHeading() {
        val b = Md.blocks("**A** and **B**")
        assertTrue(b[0] is Md.Block.Para)
    }
}
