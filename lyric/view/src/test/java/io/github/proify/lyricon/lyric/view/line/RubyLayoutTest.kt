package io.github.proify.lyricon.lyric.view.line

import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.lyricMetadataOf
import org.junit.Assert.*
import org.junit.Test

class RubyLayoutTest {
    private fun word(text: String, start: Long = 0, end: Long = 1000) =
        LyricWord(begin = start, end = end, text = text)

    private fun layout(columns: List<RubyColumn>) =
        RubyLayout(columns, 20f, { it.length * 20f }, { it.length * 8f })

    @Test fun wideReadingExpandsOnlyItsColumnAndKeepsSiblingsCentered() {
        val columns = RubyAlignment.plan(listOf(word("君の名")), "kimi no na", null)!!
        val row = layout(columns)
        assertEquals(72f, row.width, .001f)
        assertEquals(6f, row.cells.first().baseX, .001f)
        assertEquals(32f, row.cells[1].baseX, .001f)
        for (cell in row.cells) {
            assertEquals(cell.baseX + cell.baseWidth / 2, cell.readingX + cell.readingWidth / 2, .001f)
        }
    }

    @Test fun explicitFragmentsKeepIndependentSweepAndExcludePunctuation() {
        val token = word("語！").copy(metadata = lyricMetadataOf(
            "lyricon.ruby.0.text" to "g", "lyricon.ruby.0.begin" to "100", "lyricon.ruby.0.end" to "200",
            "lyricon.ruby.1.text" to "o", "lyricon.ruby.1.begin" to "700", "lyricon.ruby.1.end" to "900"))
        val cell = layout(RubyAlignment.plan(listOf(token), "go", null)!!).cells.single()
        assertEquals(2f, cell.readingX, .001f)
        assertEquals(10f, cell.sweepDistance(500), .001f)
        assertEquals(25f, cell.sweepDistance(800), .001f)
        assertEquals(10f, cell.readingX + 8f, .001f)
    }

    @Test fun missingFragmentTimesFillOnlyTheGapBeforeTheNextAuthoredStart() {
        val cell = layout(listOf(RubyColumn("字", 0, 1000, 0,
            listOf(RubyPart("a"), RubyPart("b", 200, 400), RubyPart("c"))))).cells.single()
        assertEquals(4f, cell.sweepDistance(100), .001f)
        assertEquals(12f, cell.sweepDistance(300), .001f)
        assertEquals(20f, cell.sweepDistance(700), .001f)
    }

    @Test fun theSameFeatherCrossesTheColumnSeamOnBothRows() {
        val row = layout(RubyAlignment.plan(listOf(word("君", 0, 500), word("の", 500, 1000)), "kimi no", null)!!)
        assertEquals(32f, row.sweepCenter(500, 12f), .001f)
        assertEquals(-18f, row.sweepCenter(0, 12f), .001f)
        assertEquals(58f, row.sweepCenter(1000, 12f), .001f)
    }

    @Test fun sparseTimedReadingStaysOnItsOwnWord() {
        val base = listOf(word("君", 0, 300), word("は", 500, 800))
        val row = layout(RubyAlignment.plan(base, "wa", listOf(word("wa", 600, 800)))!!)
        assertTrue(row.cells.first().reading.isEmpty())
        assertEquals("wa", row.cells.last().reading)
        assertEquals(20f, row.cursor(400), .001f)
        assertEquals(0f, row.cells.last().sweepDistance(500), .001f)
        assertNull(RubyAlignment.plan(base, "unmatched", null))
    }

    @Test fun punctuationDoesNotConsumeASyllableAndSupplementaryCharactersStayWhole() {
        val plan = RubyAlignment.plan(listOf(word("「𠮷」野")), "yoshi no", null)!!
        assertEquals("「𠮷」野", plan.joinToString("") { it.text })
        assertEquals(listOf("yoshi", "no"), plan.flatMap { it.parts }.map { it.text })
    }
}
