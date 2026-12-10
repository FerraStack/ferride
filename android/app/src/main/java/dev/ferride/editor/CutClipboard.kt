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

    /** Records on [clip], whose text is [text], that its pieces are the (start, end) ranges [pieces] of that text. */
    fun attach(clip: ClipData, text: String, pieces: List<Pair<Int, Int>>) {
        clip.description.extras = PersistableBundle().apply {
            putIntArray(PIECES, pieces.flatMap { listOf(it.first, it.second) }.toIntArray())
            putInt(TEXT_HASH, text.hashCode())
        }
    }

    /**
     * The pieces of [clip] as text when it was made by Cut, its text is [text] and there is one piece for each of
     * [cursors] cursors (one included); null otherwise, and then the text is pasted as it is.
     */
    fun pieces(clip: ClipData, text: String, cursors: Int): List<String>? {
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
        return parts
    }
}
