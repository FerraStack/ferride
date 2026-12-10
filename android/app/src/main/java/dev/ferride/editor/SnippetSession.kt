package dev.ferride.editor

/**
 * The tab stops of one inserted snippet while the user walks them.
 *
 * Every range of every stop is followed through each edit (typing, deleting,
 * replacing a selection, a completion): a stop the edit overwrote is dropped
 * (Tab skips it), the others move with the text, and the ranges of a repeated
 * stop (`${1:name} = $1`) are kept equal to the first one as it is edited.
 * The session ends when the caret leaves the inserted text.
 */
internal class SnippetSession private constructor(
    private val stops: List<Stop>,
    private val regionStart: Int,
    private var regionEnd: Int,
    /** The most characters the snippet's text may reach through its mirrors (see [MAX_LENGTH]). */
    private val limit: Int = MAX_LENGTH,
) {
    /**
     * `[start, end)` in document offsets. [id] is the span's number in the body's source order (a
     * span that opens earlier has a lower one) and [parent] the span that encloses it: ranges that
     * are empty or equal can't tell their order or nesting apart by position alone.
     */
    class Span(var start: Int, var end: Int, val id: Int = 0) {
        var parent: Span? = null
    }

    /** One tab stop; the first span is the one Tab selects, the rest mirror it. */
    class Stop(val index: Int, val spans: MutableList<Span>, val choices: List<String>) {
        var alive = true
        val primary: Span get() = spans.first()
    }

    /** One copy of a batch: its span and where it sat before the batch. */
    private class Write(val span: Span, val start: Int, val end: Int)

    /**
     * Whether a flat body's copies are written as one batch (the default). False writes them one by one,
     * as the walk always did, which the batch is checked against.
     */
    internal var batchMirrors = true

    /** Span visits made folding edits into the stops: the work the copies cost (a measure for the tests). */
    internal var visits = 0L

    /** The stops and their spans as they are now (for the tests). */
    internal val walk: List<Stop> get() = stops

    private var current = 0

    /** Whether any span sits inside another (a body without nested placeholders skips the ancestry walk). */
    private val nested = stops.any { stop -> stop.spans.any { it.parent != null } }

    /**
     * Why the last [onEdit] ended the snippet when it was not the caret leaving or the stop being
     * overwritten (what the user should read), or null.
     */
    var endReason: String? = null
        private set

    /**
     * A mirror's text was replaced (`[start, end)` by [inserted] characters): the
     * view moves what it tracks in the document, such as an IME composition.
     */
    var onMirrorReplaced: ((start: Int, end: Int, inserted: Int) -> Unit)? = null

    /** The document as the last edit or selection change left it, to find out what the next edit did. */
    private var snapText = ""
    private var snapLength = 0
    private var snapSel = Sel.caret(0)

    val currentStop: Stop get() = stops[current]
    val isLast: Boolean get() = current == stops.lastIndex

    /** Whether the snippet has stops to walk (a body with only `$0` needs no session). */
    val hasStops: Boolean get() = stops.size > 1

    fun contains(offset: Int): Boolean = offset in regionStart..regionEnd

    /** Remembers the document as it is now; call after every selection the view sets itself. */
    fun snapshot(m: EditorModel) {
        snapText = m.textRange(regionStart, regionEnd.coerceAtMost(m.length))
        snapLength = m.length
        snapSel = m.selection
    }

    /** The next stop that is still there, or null when none is left. */
    fun advance(): Stop? {
        var k = current + 1
        while (k < stops.size && !stops[k].alive) k++
        if (k >= stops.size) return null
        current = k
        return stops[k]
    }

    /** The previous stop that is still there, or null when [currentStop] is the first one. */
    fun retreat(): Stop? {
        var k = current - 1
        while (k >= 0 && !stops[k].alive) k--
        if (k < 0) return null
        current = k
        return stops[k]
    }

    /** A selection change: false when the caret left the snippet. */
    fun onSelection(m: EditorModel): Boolean {
        if (!contains(m.selection.head)) return false
        snapSel = m.selection
        return true
    }

    /**
     * Folds the edit the model just went through into the stops (and keeps the
     * mirrors of the current stop equal to it). False when the snippet is over:
     * the edit left it or overwrote the current stop.
     */
    fun onEdit(m: EditorModel): Boolean {
        val delta = m.length - snapLength
        val newEnd = regionEnd + delta
        val head = m.selection.head
        if (newEnd < regionStart || head < regionStart || head > newEnd) return false
        val old = snapText
        val new = m.textRange(regionStart, newEnd)
        val edit = locate(old, new, snapSel, head - regionStart)
        if (edit != null) {
            val p = regionStart + edit.start
            val stop = stops[current]
            val inPrimary = p >= stop.primary.start && p + edit.removed <= stop.primary.end
            regionEnd = newEnd
            apply(p, edit.removed, edit.inserted, stop.primary)
            if (!stop.alive) return false
            if (inPrimary && !syncMirrors(m)) return false
        }
        snapshot(m)
        return true
    }

    private class Edit(val start: Int, val removed: Int, val inserted: Int)

    /**
     * What changed between [old] and [new] (the text of the snippet before and
     * after one edit). The selection and caret before the edit tell a
     * replacement from a lookalike; failing those, the common prefix and suffix do.
     */
    private fun locate(old: String, new: String, sel: Sel, head: Int): Edit? {
        if (old == new) return null
        val delta = new.length - old.length
        fun fits(p: Int, r: Int, ins: Int): Boolean =
            p >= 0 && r >= 0 && ins >= 0 && p + r <= old.length && p + ins <= new.length &&
                ins - r == delta &&
                old.regionMatches(0, new, 0, p) &&
                old.regionMatches(p + r, new, p + ins, old.length - p - r)

        val from = sel.start - regionStart
        val to = sel.end - regionStart
        if (from != to) {
            if (fits(from, to - from, delta + to - from)) return Edit(from, to - from, delta + to - from)
        } else if (delta > 0) {
            if (fits(from, 0, delta)) return Edit(from, 0, delta)
        } else if (delta < 0) {
            val backspace = Edit(from + delta, -delta, 0)
            val forward = Edit(from, -delta, 0)
            val ordered = if (head == from + delta) listOf(backspace, forward) else listOf(forward, backspace)
            ordered.firstOrNull { fits(it.start, it.removed, it.inserted) }?.let { return it }
        }
        val shortest = minOf(old.length, new.length)
        var prefix = 0
        while (prefix < shortest && old[prefix] == new[prefix]) prefix++
        var suffix = 0
        while (suffix < shortest - prefix && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
        return Edit(prefix, old.length - prefix - suffix, new.length - prefix - suffix)
    }

    /**
     * Moves every span through the replacement of `[p, p + removed)` by [inserted]
     * characters. [own] is the span the edit belongs to (what the user is typing
     * into, or the mirror being rewritten): it grows when the edit touches its
     * edge and survives being replaced whole, and so do the spans that enclose it
     * (an edit in `${2:${3:x}}`'s inner stop is an edit of stop 2 as well). Any other
     * span the edit overwrites (or cuts) is dropped.
     */
    private fun apply(p: Int, removed: Int, inserted: Int, own: Span) {
        val e = p + removed
        val d = inserted - removed
        val enclosing = HashSet<Span>()
        var up = own.parent
        while (up != null && enclosing.add(up)) up = up.parent
        val doomed = insideReplaced(p, e, own, enclosing)
        for (stop in stops) {
            if (!stop.alive) continue
            val primary = stop.primary
            val spans = stop.spans.iterator()
            while (spans.hasNext()) {
                val span = spans.next()
                visits++
                if (span in doomed || !move(span, p, e, d, inserted, own, span in enclosing)) {
                    if (span === primary) {
                        stop.alive = false
                        break
                    }
                    spans.remove()
                }
            }
        }
    }

    /**
     * The spans that sat inside text the edit replaced whole, found by the recorded nesting (a position
     * can't say it: an empty child at the edge of its parent has the same offset as the text beside the
     * parent). A parent [own] or any span the edit covers entirely takes its children with it, the empty
     * ones at either edge too; the spans that enclose [own] are the edit's own and never go. A span that
     * only touches the replaced range from outside (an adjacent sibling) keeps its place.
     */
    private fun insideReplaced(p: Int, e: Int, own: Span, enclosing: Set<Span>): Set<Span> {
        if (e == p || !nested) return emptySet() // an insertion replaces nothing
        fun replacedWhole(a: Span) = a.start < a.end && p <= a.start && a.end <= e
        val doomed = HashSet<Span>()
        for (stop in stops) {
            if (!stop.alive) continue
            for (span in stop.spans) {
                var a = span.parent // a tree: a parent opens before its children
                while (a != null) {
                    if ((a === own || a !in enclosing) && replacedWhole(a)) {
                        doomed += span
                        break
                    }
                    a = a.parent
                }
            }
        }
        return doomed
    }

    /** One span through one edit; false when the edit destroyed it. */
    private fun move(span: Span, p: Int, e: Int, d: Int, inserted: Int, own: Span, encloses: Boolean): Boolean {
        val s = span.start
        val t = span.end
        // The edit is the span's own (or inside what encloses its own): the span grows with it.
        val grows = span === own || encloses
        if (p == e) { // an insertion
            when {
                p < s -> { span.start += d; span.end += d }
                p > t -> {}
                s == t -> {
                    // An empty span at the insertion: it stays before the text when it comes before the
                    // span being typed into in the body (`$2$1`: typing in 1 leaves 2 in front of it),
                    // else it follows the text.
                    when {
                        grows -> span.end += d
                        span.id < own.id -> {}
                        else -> { span.start += d; span.end += d }
                    }
                }
                p == s -> if (grows) span.end += d else { span.start += d; span.end += d }
                p == t -> { if (grows) span.end += d }
                else -> span.end += d
            }
            return true
        }
        when {
            e <= s -> { span.start += d; span.end += d }
            p >= t -> {}
            p == s && e == t -> if (grows) span.end = p + inserted else return false
            p >= s && e <= t -> span.end += d
            else -> return false // covers the span or cuts across its edge
        }
        return true
    }

    /**
     * After an edit inside the current stop: its other ranges show the same text. The whole batch is
     * measured first: when the copies would take the snippet past [limit] none is written, the user's
     * own edit stays, and false ends the snippet ([endReason] says why).
     */
    private fun syncMirrors(m: EditorModel): Boolean {
        val stop = stops[current]
        if (stop.spans.size < 2) return true
        val text = m.textRange(stop.primary.start, stop.primary.end)
        // What the copies add (the ones that shrink don't make room for the others: the worst order counts).
        var growth = 0L
        for (mirror in stop.spans.drop(1)) growth += maxOf(0, text.length - (mirror.end - mirror.start))
        if (growth > 0 && (regionEnd - regionStart) + growth > limit) {
            endReason = "The snippet ended: its copies of this field would take it past " +
                "${"%,d".format(java.util.Locale.US, limit)} characters. Your text is kept and the copies were left as they were."
            return false
        }
        // A copy that already shows the text is left alone: no write, no move.
        val differing = stop.spans.drop(1).filter { m.textRange(it.start, it.end) != text }
        if (differing.isEmpty()) return true
        val order = if (batchMirrors && !nested) batchOrder(differing, stop.primary) else null
        return if (order != null) writeBatch(m, stop, text, order) else writeOneByOne(m, stop, text)
    }

    /**
     * The copies in the order the one-by-one walk writes them (last to first; copies at one offset by id),
     * or null when a batch can't stand in for that walk: duplicate ids, copies that overlap, or empty copies
     * in an empty stop (none that the snippet's own edits make). Copies of different lengths are fine: each
     * one is written and moved by its own range, as the walk does.
     */
    private fun batchOrder(copies: List<Span>, primary: Span): List<Span>? {
        if (copies.any { it.start == it.end } && primary.start == primary.end) return null
        if (copies.mapTo(HashSet<Int>()) { it.id }.size != copies.size) return null
        val ascending = copies.sortedWith(compareBy<Span>({ it.start }, { it.id }))
        for (i in 1 until ascending.size) if (ascending[i].start < ascending[i - 1].end) return null
        return copies.sortedWith(compareBy<Span>({ -it.start }, { it.id }))
    }

    /**
     * The copies in [order] written as one model call and one pass over the spans, leaving the spans,
     * the callback and the caret where [writeOneByOne] leaves them.
     */
    private fun writeBatch(m: EditorModel, stop: Stop, text: String, order: List<Span>): Boolean {
        var anchor = m.selection.anchor
        var head = m.selection.head
        val primaryEnd = stop.primary.end
        val before = order.map { Write(it, it.start, it.end) }
        // Joined to the edit that caused it: one Undo (and Redo) covers the stop and its copies.
        val inserted = m.replaceEachJoined(before.map { Sel(it.start, it.end) }, text)
        moveBatch(before, inserted)
        // Copy by copy, in the order the walk wrote them: where each copy was written (the ones at one offset
        // move along as each is written) and whether the caret stays with the stop being typed into.
        var atOffset = -1
        var placed = 0
        for (w in before) {
            val d = inserted - (w.end - w.start)
            if (w.start != atOffset) {
                atOffset = w.start
                placed = 0
            }
            val s = w.start + inserted * placed
            placed++
            val e = s + (w.end - w.start)
            val after = w.start >= primaryEnd
            onMirrorReplaced?.invoke(s, e, inserted)
            fun shifts(at: Int): Boolean = at >= e && !(after && s == e && at == e)
            if (shifts(anchor)) anchor += d
            if (shifts(head)) head += d
            regionEnd += d
        }
        // The caret the user sees is also the one Redo gives back: the model recorded the one the last
        // copy's write mapped, which can sit on the other side of text typed at the same offset.
        m.setSelectionAfterEdit(Sel(anchor, head))
        return true
    }

    /**
     * Moves every span through the batch [before] (each copy becomes `inserted` characters, from the range it
     * had before the batch; the ranges may differ in length) in one pass: a span moves by the change of every
     * copy before its start, and by the copies that land on its offset: all of them when the span is not
     * empty, the ones with a lower id when it is (the walk's order at one offset). A copy's own span grows
     * to its new text.
     */
    private fun moveBatch(before: List<Write>, inserted: Int) {
        val asc = before.sortedWith(compareBy<Write>({ it.start }, { it.end }, { it.span.id }))
        val prefix = LongArray(asc.size + 1)
        for (i in asc.indices) prefix[i + 1] = prefix[i] + (inserted - (asc[i].end - asc[i].start))
        val owned = before.mapTo(HashSet<Span>()) { it.span }
        for (stop in stops) {
            if (!stop.alive) continue
            for (span in stop.spans) {
                visits++
                val a = span.start
                val b = span.end
                val below = firstAtOrAfter(asc, a) // the copies that start before a
                val atEnd = firstAfter(asc, a) // [below, atEnd): the copies that are empty at a
                val onOffset = if (a < b) {
                    (atEnd - below) * inserted
                } else {
                    lowerIdCount(asc, below, atEnd, span.id) * inserted
                }
                val start = a + prefix[below].toInt() + onOffset
                span.start = start
                span.end = if (span in owned) start + inserted else start + (b - a)
            }
        }
        visits += asc.size
    }

    /** The first index of [asc] whose start is at least [offset]. */
    private fun firstAtOrAfter(asc: List<Write>, offset: Int): Int {
        var lo = 0
        var hi = asc.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (asc[mid].start < offset) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** The first index of [asc] past the copies at [offset] that are empty, and past every copy starting later. */
    private fun firstAfter(asc: List<Write>, offset: Int): Int {
        var lo = 0
        var hi = asc.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val w = asc[mid]
            if (w.start > offset || (w.start == offset && w.end > offset)) hi = mid else lo = mid + 1
        }
        return lo
    }

    /** How many of `asc[lo until hi]` (copies at one offset, by id) have an id below [id]. */
    private fun lowerIdCount(asc: List<Write>, lo: Int, hi: Int, id: Int): Int {
        var l = lo
        var h = hi
        while (l < h) {
            val mid = (l + h) ushr 1
            if (asc[mid].span.id < id) l = mid + 1 else h = mid
        }
        return l - lo
    }

    /** The copies as one walk writes them: one model call per copy, and [apply] for each. */
    private fun writeOneByOne(m: EditorModel, stop: Stop, text: String): Boolean {
        var anchor = m.selection.anchor
        var head = m.selection.head
        var rewrote = false
        // Last to first, so the offsets of the ones still to do stay valid.
        for (mirror in stop.spans.drop(1).sortedByDescending { it.start }) {
            val s = mirror.start
            val e = mirror.end
            if (m.textRange(s, e) == text) continue
            // Joined to the edit that caused it: one Undo (and Redo) covers the stop and its mirrors.
            // A mirror at or after the stop's end: a caret at that boundary stays with the stop being
            // typed into (`$1$1`: typing `a` then `b` gives `abab`, not `aab`).
            val after = s >= stop.primary.end
            val inserted = m.replaceJoined(s, e, text) - s
            onMirrorReplaced?.invoke(s, e, inserted)
            val d = inserted - (e - s)
            apply(s, e - s, inserted, mirror)
            regionEnd += d
            rewrote = true
            fun shifts(at: Int): Boolean = at >= e && !(after && s == e && at == e)
            if (shifts(anchor)) anchor += d
            if (shifts(head)) head += d
        }
        // The caret the user sees is also the one Redo gives back: the model recorded the one the last
        // mirror's write mapped, which can sit on the other side of text typed at the same offset.
        if (rewrote) m.setSelectionAfterEdit(Sel(anchor, head))
        return true
    }

    companion object {
        private const val FALLBACK_ID = 1_000_000

        /** The most characters a snippet may hold: the expansion limit of the Rust core (`MAX_OUTPUT`), kept while it is edited. */
        const val MAX_LENGTH = 1 shl 20

        /**
         * The session for [expanded], inserted at [base] (the model reported
         * [insertedLength] characters). The model may have converted line endings
         * (`\r\n` to `\n` in an LF file, `\n` to `\r\n` in a CRLF one): every
         * stop is placed on the text the model really holds, found by walking it
         * beside [ExpandedSnippet.text] ([snippetOffsets]).
         */
        fun create(
            m: EditorModel,
            expanded: ExpandedSnippet,
            base: Int,
            insertedLength: Int,
            limit: Int = MAX_LENGTH,
        ): SnippetSession {
            val actual = m.textRange(base, (base + insertedLength).coerceAtMost(m.length))
            val map = snippetOffsets(expanded.text, actual)
            fun at(offset: Int): Int = base + map[offset.coerceIn(0, expanded.text.length)]
            val byId = HashMap<Int, Span>()
            val parents = ArrayList<Pair<Span, Int>>()
            var spare = FALLBACK_ID // a body expanded without places: ids in creation order
            val stops = expanded.stops.map { stop ->
                val spans = stop.ranges.mapIndexed { i, range ->
                    val place = stop.places.getOrNull(i)
                    Span(at(range.first), at(range.last + 1), place?.id ?: spare++).also { span ->
                        byId[span.id] = span
                        if (place != null && place.parent >= 0) parents += span to place.parent
                    }
                }
                Stop(stop.index, spans.toMutableList(), stop.choices)
            }
            for ((span, parentId) in parents) span.parent = byId[parentId]
            return SnippetSession(stops, base, base + insertedLength, limit).also { it.snapshot(m) }
        }
    }
}

/**
 * For every offset of [expected] (the text a snippet expanded to, `0..length`), where it is in
 * [actual] (what the model stored). The two differ only in line breaks: a `\r\n`, `\r` or `\n` of
 * [expected] is one break, and it is one break of any of those kinds in [actual]. A position inside
 * a `\r\n` pair maps to the start of the break. If the texts differ in anything else the rest is
 * mapped one to one, clamped to [actual].
 */
internal fun snippetOffsets(expected: String, actual: String): IntArray {
    val map = IntArray(expected.length + 1)
    fun breakLength(text: String, at: Int): Int = when {
        at >= text.length -> 0
        text[at] == '\n' -> 1
        text[at] == '\r' -> if (at + 1 < text.length && text[at + 1] == '\n') 2 else 1
        else -> 0
    }
    var i = 0
    var j = 0
    while (i < expected.length) {
        val e = breakLength(expected, i)
        val a = breakLength(actual, j)
        if (e > 0 && a > 0) {
            for (k in 0 until e) map[i + k] = j
            i += e
            j += a
        } else if (e == 0 && a == 0 && j < actual.length && expected[i] == actual[j]) {
            map[i] = j
            i++
            j++
        } else {
            break
        }
    }
    // A difference other than line breaks: keep the rest in step, inside the text.
    while (i < expected.length) {
        map[i] = j.coerceAtMost(actual.length)
        i++
        j++
    }
    map[expected.length] = j.coerceAtMost(actual.length)
    return map
}
