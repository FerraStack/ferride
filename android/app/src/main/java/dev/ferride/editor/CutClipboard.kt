package dev.ferride.editor

import android.content.ClipData
import android.os.PersistableBundle

/**
 * What Cut leaves on the clipboard beside its text: where each piece it removed sits in that text, so that Paste
 * puts every piece back at the cursor it came from. The record rides on the clip's description, not in the text, so
 * a text from anywhere else has no record and is pasted as the text it is. The record also holds the hash of the text
 * it describes, so one that does not fit its text is ignored.
 */
internal object CutClipboard {
    private const val PIECES = "dev.ferride.cut.pieces"
    private const val TEXT_HASH = "dev.ferride.cut.textHash"
    private const val TAIL_BREAK = "dev.ferride.cut.tailBreak"

    /**
     * The pieces of a Cut, in cursor order. A last line that had no line break in the document was cut with one added
     * to the clip ([tailBreak] characters, 0 when none), so the clip ends a line; [textsFor] takes it off again.
     */
    class Pieces(private val texts: List<String>, private val tailBreak: Int) {
        /**
         * The text Paste puts at each cursor. The last piece goes back without the break it gained only when the last
         * cursor is at the end of the document, where that line was cut from; anywhere else it keeps its break.
         */
        fun textsFor(lastCursorAtEnd: Boolean): List<String> {
            if (tailBreak == 0 || !lastCursorAtEnd) return texts
            return texts.dropLast(1) + listOf(texts.last().dropLast(tailBreak))
        }
    }

    /**
     * Records on [clip], whose text is [text], that its pieces are the (start, end) ranges [pieces] of that text, and
     * that the last piece ends with a [tailBreak]-character line break which Cut added.
     */
    fun attach(clip: ClipData, text: String, pieces: List<Pair<Int, Int>>, tailBreak: Int) {
        clip.description.extras = PersistableBundle().apply {
            putIntArray(PIECES, pieces.flatMap { listOf(it.first, it.second) }.toIntArray())
            putInt(TEXT_HASH, text.hashCode())
            putInt(TAIL_BREAK, tailBreak)
        }
    }

    /**
     * The pieces of [clip] when it was made by Cut, its text is [text] and there is one piece for each of [cursors]
     * cursors (one included); null otherwise, and then the text is pasted as it is.
     */
    fun pieces(clip: ClipData, text: String, cursors: Int): Pieces? {
        if (cursors < 1) return null
        val bundle = clip.description.extras ?: return null
        if (!bundle.containsKey(TEXT_HASH) || bundle.getInt(TEXT_HASH) != text.hashCode()) return null
        val bounds = bundle.getIntArray(PIECES) ?: return null
        if (bounds.size != 2 * cursors) return null
        val parts = ArrayList<String>(cursors)
        var previousEnd = 0
        for (i in 0 until cursors) {
            val start = bounds[2 * i]
            val end = bounds[2 * i + 1]
            if (start < previousEnd || end < start || end > text.length) return null
            parts += text.substring(start, end)
            previousEnd = end
        }
        val tail = bundle.getInt(TAIL_BREAK, 0)
        val last = parts.last()
        val endsLine = last.endsWith('\n') || last.endsWith('\r')
        if (tail < 0 || (tail > 0 && (tail > last.length || !endsLine))) return null
        return Pieces(parts, tail)
    }
}
