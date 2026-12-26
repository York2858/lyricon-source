package io.github.proify.lyricon.lyric.view.line

import io.github.proify.lyricon.lyric.model.LyricWord
import java.text.Bidi
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max

/** A base token may own several independently timed ruby fragments, or none. */
internal data class RubyPart(val text: String, val begin: Long? = null, val end: Long? = null)
internal data class RubyColumn(
    val text: String, val begin: Long, val end: Long, val wordIndex: Int,
    val parts: List<RubyPart> = emptyList()
)

private fun spoken(cp: Int) = Character.isLetterOrDigit(cp) ||
    Character.getType(cp).toByte() in Character.NON_SPACING_MARK..Character.COMBINING_SPACING_MARK

private fun String.hasLetters(): Boolean {
    var i = 0
    while (i < length) {
        val cp = codePointAt(i)
        if (spoken(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

internal object RubyAlignment {
    private val spaces = Regex("\\s+")

    private fun fragments(word: LyricWord): List<RubyPart> {
        val data = word.metadata ?: return emptyList()
        return buildList {
            for (index in 0 until data.size) {
                val key = "lyricon.ruby.$index"
                val text = data["$key.text"]?.trim()?.takeIf { it.isNotBlank() } ?: break
                add(RubyPart(text, data["$key.begin"]?.toLongOrNull(), data["$key.end"]?.toLongOrNull()))
            }
        }
    }

    fun plan(words: List<LyricWord>, reading: String, timed: List<LyricWord>?): List<RubyColumn>? {
        if (words.isEmpty() || words.any { it.end <= it.begin || it.text.isNullOrEmpty() }) return null
        val base = words.mapIndexed { i, word ->
            RubyColumn(word.text.orEmpty(), word.begin, word.end, i, fragments(word))
        }
        if (base.any { it.parts.isNotEmpty() }) return base
        val syllables = reading.trim().split(spaces).filter { it.hasLetters() }
        if (syllables.isEmpty()) return null
        // A provider may send a complete CJK phrase in one token. Only split when the
        // reading count proves the association. Never slice a UTF-16 surrogate pair.
        val visible = base.count { it.text.hasLetters() }
        val expected = timed?.count { it.text.orEmpty().hasLetters() }?.takeIf { it > 0 } ?: syllables.size
        val split = if (expected > visible) base.flatMap { splitCjk(it) } else base
        val columns = if (split.count { it.text.hasLetters() } == expected) split else base
        val indices = columns.indices.filter { columns[it].text.hasLetters() }
        if (indices.isEmpty()) return null
        val groups = Array(columns.size) { mutableListOf<RubyPart>() }
        if (!timed.isNullOrEmpty()) {
            val parts = timed.filter { it.text.orEmpty().hasLetters() }
            for ((index, word) in parts.withIndex()) {
                val text = word.text?.trim()?.takeIf { it.hasLetters() } ?: continue
                val middle = word.begin + (word.end - word.begin) / 2
                val i = if (columns !== base && parts.size == indices.size) indices[index]
                    else indices.firstOrNull { middle in columns[it].begin until columns[it].end } ?: return null
                groups[i].add(RubyPart(text, word.begin, word.end))
            }
            if (groups.all { it.isEmpty() }) return null
        } else {
            if (indices.size != syllables.size) return null
            indices.forEachIndexed { j, i -> groups[i].add(RubyPart(syllables[j])) }
        }
        return columns.mapIndexed { i, column -> column.copy(parts = groups[i]) }
    }

    private fun splitCjk(c: RubyColumn): List<RubyColumn> {
        if (c.text.length <= 1) return listOf(c)
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(c.text)
        val pieces = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val s = c.text.substring(start, end)
            val cp = s.codePointAt(0)
            val cjk = cp in 0x3040..0x30ff || cp in 0x3400..0x9fff || cp in 0xac00..0xd7af ||
                cp in 0x20000..0x323af
            when {
                !s.hasLetters() && pieces.isNotEmpty() -> pieces[pieces.lastIndex] += s
                !cjk && pieces.isNotEmpty() && pieces.last().last().isLetterOrDigit() &&
                    pieces.last().last().code < 0x3000 -> pieces[pieces.lastIndex] += s
                else -> pieces.add(s)
            }
            start = end
            end = iterator.next()
        }
        if (pieces.size < 2 || c.end - c.begin < pieces.size) return listOf(c)
        fun at(i: Int) = c.begin + (c.end - c.begin) * i / pieces.size
        return pieces.mapIndexed { i, text -> c.copy(text = text, begin = at(i), end = at(i + 1)) }
    }
}

internal data class RubySpan(val start: Float, val end: Float, val beginMs: Long, val endMs: Long) {
    fun fraction(time: Long) = when {
        time < beginMs -> 0f
        time >= endMs -> 1f
        else -> (time - beginMs).toFloat() / (endMs - beginMs)
    }

    fun distance(time: Long): Float = when {
        time < beginMs -> start
        time >= endMs -> end
        else -> start + (end - start) * ((time - beginMs).toFloat() / (endMs - beginMs))
    }
}

internal class RubyCell(
    val column: RubyColumn, val left: Float, val right: Float,
    val baseX: Float, val baseWidth: Float, val reading: String, val readingX: Float,
    val readingWidth: Float, val spans: List<RubySpan>
) {
    fun sweepDistance(time: Long): Float {
        for (span in spans) if (time < span.endMs) return span.distance(time)
        return right - left
    }
    var distanceBefore = 0f
}

/** Geometry is shared by the two views. Widths and text boundaries are computed only at layout. */
internal class RubyLayout(
    columns: List<RubyColumn>, val baseSize: Float,
    measureBase: (String) -> Float, measureReading: (String) -> Float
) {
    val cells: List<RubyCell>
    val width: Float

    init {
        val order = columns.indices.toList().toTypedArray()
        val bidi = Bidi(columns.joinToString("") { it.text }, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
        if (!bidi.isLeftToRight) {
            var offset = 0
            val levels = ByteArray(columns.size) { i ->
                bidi.getLevelAt(offset).toByte().also { offset += columns[i].text.length }
            }
            Bidi.reorderVisually(levels, 0, order, 0, order.size)
        }
        var x = 0f
        val placed = arrayOfNulls<RubyCell>(columns.size)
        for (i in order) {
            val c = columns[i]
            val reading = c.parts.joinToString("") { it.text }
            val baseWidth = measureBase(c.text)
            val readingWidth = measureReading(reading)
            val columnWidth = ceil(max(baseWidth, readingWidth))
            val baseX = x + (columnWidth - baseWidth) / 2
            val center = baseX + letterCenter(c.text, baseWidth, measureBase)
            val readingX = (center - letterCenter(reading, readingWidth, measureReading))
                .coerceIn(x, x + (columnWidth - readingWidth).coerceAtLeast(0f))
            val spans = schedule(c, reading, readingX - x, columnWidth, measureReading)
            placed[i] = RubyCell(c, x, x + columnWidth, baseX, baseWidth, reading, readingX, readingWidth, spans)
            x += columnWidth
        }
        cells = placed.requireNoNulls().asList()
        width = x
        var distance = 0f
        for (cell in cells) {
            cell.distanceBefore = distance
            distance += cell.right - cell.left
        }
    }

    // Untimed runs occupy only the interval between their authored neighbours.
    private fun schedule(c: RubyColumn, text: String, inset: Float, columnWidth: Float,
        measure: (String) -> Float): List<RubySpan> {
        if (c.parts.none { it.begin != null || it.end != null }) {
            return listOf(RubySpan(0f, columnWidth, c.begin, c.end))
        }
        var chars = 0
        val edges = FloatArray(c.parts.size + 1)
        c.parts.forEachIndexed { i, part ->
            chars += part.text.length
            edges[i + 1] = if (i == c.parts.lastIndex) columnWidth else
                (inset + measure(text.substring(0, chars))).coerceIn(edges[i], columnWidth)
        }
        var time = c.begin
        return buildList {
            var i = 0
            while (i < c.parts.size) {
                val part = c.parts[i]
                time = (part.begin ?: time).coerceIn(time, c.end)
                var limit = i + 1
                while (limit < c.parts.size && c.parts[limit - 1].end == null && c.parts[limit].begin == null) limit++
                val end = (c.parts[limit - 1].end ?: c.parts.getOrNull(limit)?.begin ?: c.end).coerceIn(time, c.end)
                val width = (edges[limit] - edges[i]).coerceAtLeast(.001f)
                val start = edges[i]
                val startTime = time
                while (i < limit) {
                    val fraction = ((edges[i + 1] - start) / width).coerceIn(0f, 1f)
                    val next = if (i + 1 == limit) end else startTime + ((end - startTime) * fraction).toLong()
                    add(RubySpan(edges[i], edges[i + 1], time, next))
                    time = next
                    i++
                }
            }
        }
    }

    fun cursor(time: Long): Float {
        for (cell in cells) {
            if (time < cell.column.end) return cell.distanceBefore + cell.sweepDistance(time)
        }
        return width
    }

    // One mask crosses the whole voice. Only its entry and exit extend beyond the text.
    fun sweepCenter(time: Long, feather: Float): Float {
        val opening = cells.first().spans.first().fraction(time)
        val closing = cells.last().spans.last().fraction(time)
        return cursor(time) + feather * (-1.5f * (1f - opening) + .5f * closing)
    }

    private fun letterCenter(text: String, width: Float, measure: (String) -> Float): Float {
        var start = 0
        var end = text.length
        while (start < end && !spoken(text.codePointAt(start))) start += Character.charCount(text.codePointAt(start))
        while (end > start && !spoken(text.codePointBefore(end))) end -= Character.charCount(text.codePointBefore(end))
        if (start == end || (start == 0 && end == text.length)) return width / 2
        return (measure(text.substring(0, start)) + measure(text.substring(0, end))) / 2
    }
}

/** Both rows follow the same playback clock and viewport, even across silent reading gaps. */
internal class RubyPair(val layout: RubyLayout, val base: LyricLineView, val reading: LyricLineView) {
    private val baseFont = base.textPaint.typeface
    private val readingFont = reading.textPaint.typeface

    fun matchesFonts() = layout.baseSize == base.textSize && baseFont === base.textPaint.typeface &&
        readingFont === reading.textPaint.typeface

    fun offset(width: Int): Float {
        val room = width - layout.width
        return when {
            room < 0 -> (width / 2f - layout.cursor(base.rubyTime)).coerceIn(room, 0f)
            base.model.isAlignedRight -> room
            base.isCenterAligned -> room / 2f
            else -> 0f
        }
    }
}
