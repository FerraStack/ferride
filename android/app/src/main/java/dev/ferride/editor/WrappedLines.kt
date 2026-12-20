package dev.ferride.editor

/**
 * A snapshot of the visual rows. rowStart has a sentinel containing the total
 * row count. Each breaks array starts with zero and is immutable after measurement.
 * The view drops the previous snapshot if the font, tab size or document changes.
 */
internal class WrappedLines(
    val version: Long,
    val width: Float,
    val rowStart: IntArray,
    val breaks: Array<IntArray>,
    val indent: FloatArray,
    val texts: List<String>,
) {
    fun matches(line: Int, source: String, start: Int, length: Int): Boolean {
        val text = texts.getOrNull(line) ?: return false
        return text.length == length && source.regionMatches(start, text, 0, length)
    }
}

/**
 * Reuse the previous measurement for lines untouched by an edit, even when a
 * paste or deletion shifted the suffix. Test the text itself, since undo and
 * multi-cursor edits can modify distant lines in the same document version.
 * Reading the snapshot and rebuilding row offsets are still linear. No extra
 * strings are allocated for matched lines and they need no Paint/ICU calls.
 */
internal fun wrapLines(
    source: String,
    version: Long,
    width: Float,
    previous: WrappedLines?,
    measure: (String, Float) -> Pair<IntArray, Float>,
): WrappedLines {
    val old = previous?.takeIf { it.width == width }
    val count = source.count { it == '\n' } + 1
    val shift = (old?.texts?.size ?: count) - count
    val texts = ArrayList<String>(count)
    val rowStart = IntArray(count + 1)
    val indent = FloatArray(count)
    var start = 0
    val breaks = Array(count) { i ->
        // Only LF ends a line, with CR stripped as in the editor's line text.
        val lf = if (i == count - 1) source.length else source.indexOf('\n', start)
        val end = if (lf > start && source[lf - 1] == '\r') lf - 1 else lf
        val length = end - start
        val reuse = when {
            old == null -> -1
            old.matches(i, source, start, length) -> i
            shift != 0 && old.matches(i + shift, source, start, length) -> i + shift
            else -> -1
        }
        val rows = if (old != null && reuse >= 0) {
            texts.add(old.texts[reuse])
            indent[i] = old.indent[reuse]
            old.breaks[reuse]
        } else {
            val text = source.substring(start, end)
            texts.add(text)
            val (measured, continuation) = measure(text, width)
            indent[i] = continuation
            measured
        }
        rowStart[i + 1] = rowStart[i] + rows.size
        start = lf + 1
        rows
    }
    return WrappedLines(version, width, rowStart, breaks, indent, texts)
}
