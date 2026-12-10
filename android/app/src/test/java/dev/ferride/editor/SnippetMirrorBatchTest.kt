package dev.ferride.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * The batched copies of a flat snippet against the one-by-one walk they replace: the same text, spans,
 * caret, callbacks and refusals, one model call per edit, one undo step, and no quadratic visits on the
 * most mirrored snippet. Plain JVM with the fake model; the real native model is checked in the Rust tests.
 */
class SnippetMirrorBatchTest {

    /** A stop as the expander reports it: its number and its ranges in source order (the first is the one Tab selects). */
    private class TestStop(val index: Int, val ranges: List<IntRange>)

    /** The expansion of [text] with [stops] (listed in the order the walk visits them, `$0` last). Places are numbered in source order; none is nested. */
    private fun expand(text: String, stops: List<TestStop>): ExpandedSnippet {
        val order = stops.flatMapIndexed { si, stop -> stop.ranges.mapIndexed { ri, r -> Triple(r, si, ri) } }
            .sortedBy { it.first.first }
        val ids = HashMap<Pair<Int, Int>, Int>()
        order.forEachIndexed { id, triple -> ids[triple.second to triple.third] = id }
        return ExpandedSnippet(
            text,
            stops.mapIndexed { si, stop ->
                ExpandedSnippet.TabStop(
                    stop.index,
                    stop.ranges,
                    places = stop.ranges.indices.map { ri -> ExpandedSnippet.Place(ids.getValue(si to ri), -1) },
                )
            },
        )
    }

    /** One walk of a snippet over a fake document, driven the way the view drives it. */
    private class Run(text: String, snippet: ExpandedSnippet, batch: Boolean, limit: Int = SnippetSession.MAX_LENGTH) {
        val m = FakeEditorModel(text, "a.kt")
        val session: SnippetSession = SnippetSession.create(m, snippet, 0, snippet.text.length, limit)
        val notes = ArrayList<String>()

        init {
            session.batchMirrors = batch
            session.onMirrorReplaced = { s, e, n -> notes += "$s,$e,$n" }
            val first = session.currentStop.primary
            m.selection = Sel(first.start, first.end)
            session.snapshot(m)
        }
    }

    /** Everything a walk leaves behind, as text: compared between the two walks after every edit. */
    private fun state(r: Run): String = buildString {
        val sel = r.m.selection
        append(r.m.text()).append('|').append(sel.anchor).append(',').append(sel.head)
        append('|').append(r.session.endReason)
        for (stop in r.session.walk) {
            append("|s").append(stop.index).append(if (stop.alive) "" else "x").append(':')
            for (span in stop.spans) append('[').append(span.start).append(',').append(span.end).append(']')
        }
        append("|n").append(r.notes.joinToString(";"))
    }

    private fun typeAtCaret(r: Run, text: String): Boolean {
        r.m.insert(text, true)
        return r.session.onEdit(r.m)
    }

    private fun replaceSelection(r: Run, text: String): Boolean {
        val sel = r.m.selection
        r.m.replace(sel.start, sel.end, text, false)
        return r.session.onEdit(r.m)
    }

    @Test
    fun coincidentEmptyCopiesTakeTheTextInTurn() {
        // `$1$1$1$0`: three empty copies at one offset; typing `a` gives `aaa`, one copy after the other.
        val snippet = expand("", listOf(TestStop(1, listOf(0 until 0, 0 until 0, 0 until 0)), TestStop(0, listOf(0 until 0))))
        val batch = Run("", snippet, batch = true)
        val walk = Run("", snippet, batch = false)
        assertTrue(typeAtCaret(batch, "a"))
        assertTrue(typeAtCaret(walk, "a"))
        assertEquals("aaa", batch.m.text())
        assertEquals(state(walk), state(batch))
        val stop = batch.session.walk.first { it.index == 1 }
        assertEquals(listOf(0 to 1, 1 to 2, 2 to 3), stop.spans.map { it.start to it.end })
        assertEquals(1, batch.m.selection.head)
    }

    @Test
    fun coincidentEmptyCopiesKeepTheirOrderAfterTheStopIsTypedIntoAgain() {
        // `$1$1` with the caret typing `a` then `b`: the walk gives `abab`, the copy after the stop's text.
        val snippet = expand("", listOf(TestStop(1, listOf(0 until 0, 0 until 0)), TestStop(0, listOf(0 until 0))))
        val batch = Run("", snippet, batch = true)
        val walk = Run("", snippet, batch = false)
        for (r in listOf(batch, walk)) {
            assertTrue(typeAtCaret(r, "a"))
            assertTrue(typeAtCaret(r, "b"))
        }
        assertEquals("abab", batch.m.text())
        assertEquals(state(walk), state(batch))
    }

    @Test
    fun adjacentNonemptyCopiesEachTakeTheText() {
        // `ab` `ab` `ab` in a row, the first one typed over: every copy follows it, none is cut.
        val snippet = expand(
            "ababab",
            listOf(TestStop(1, listOf(0 until 2, 2 until 4, 4 until 6)), TestStop(0, listOf(6 until 6))),
        )
        val batch = Run("ababab", snippet, batch = true)
        val walk = Run("ababab", snippet, batch = false)
        for (r in listOf(batch, walk)) {
            r.m.selection = Sel(0, 2)
            r.session.snapshot(r.m)
            assertTrue(replaceSelection(r, "xyz"))
        }
        assertEquals("xyzxyzxyz", batch.m.text())
        val copies = batch.session.walk.first { it.index == 1 }.spans
        assertEquals(listOf(0 to 3, 3 to 6, 6 to 9), copies.map { it.start to it.end })
        assertEquals(state(walk), state(batch))
    }

    @Test
    fun crlfCopiesKeepTheirLineBreaksAndTheirPlaces() {
        // The copies hold a CRLF; the batch writes the typed text's CRLF as it is and every copy lands on its own place.
        val snippet = expand("a\r\nb-a\r\nb", listOf(TestStop(1, listOf(0 until 4, 5 until 9)), TestStop(0, listOf(9 until 9))))
        val batch = Run("a\r\nb-a\r\nb", snippet, batch = true)
        val walk = Run("a\r\nb-a\r\nb", snippet, batch = false)
        for (r in listOf(batch, walk)) {
            r.m.selection = Sel(0, 4)
            r.session.snapshot(r.m)
            assertTrue(replaceSelection(r, "p\r\nq"))
        }
        assertEquals("p\r\nq-p\r\nq", batch.m.text())
        assertEquals(state(walk), state(batch))
    }

    @Test
    fun aPasteThatWouldGrowTheCopiesPastTheLimitIsRefusedAndWritesNothing() {
        // Limit 3: typing `bc` into `a` would take the copy from one character to three, past the limit.
        val snippet = expand("aa", listOf(TestStop(1, listOf(0 until 1, 1 until 2)), TestStop(0, listOf(2 until 2))))
        val batch = Run("aa", snippet, batch = true, limit = 3)
        val walk = Run("aa", snippet, batch = false, limit = 3)
        for (r in listOf(batch, walk)) {
            r.m.selection = Sel(1, 1)
            r.session.snapshot(r.m)
            assertEquals(false, typeAtCaret(r, "bc"))
            assertNotNull(r.session.endReason)
            assertEquals("abca", r.m.text())
            r.m.undo()
            assertEquals("aa", r.m.text())
        }
        assertEquals(state(walk), state(batch))
        assertTrue("a refused paste calls back for nothing", batch.notes.isEmpty())
    }

    @Test
    fun oneUndoTakesBackTheStopAndEveryCopyAndOneRedoBringsThemBack() {
        val snippet = expand("a-a-a", listOf(TestStop(1, listOf(0 until 1, 2 until 3, 4 until 5)), TestStop(0, listOf(5 until 5))))
        val run = Run("a-a-a", snippet, batch = true)
        run.m.selection = Sel(0, 1)
        run.session.snapshot(run.m)
        assertTrue(replaceSelection(run, "bb"))
        assertEquals("bb-bb-bb", run.m.text())
        assertTrue(run.m.undo())
        assertEquals("a-a-a", run.m.text())
        assertTrue(run.m.redo())
        assertEquals("bb-bb-bb", run.m.text())
    }

    @Test
    fun theMostMirroredStopWritesEachSpanOnceNotOnceForEachCopy() {
        // 4,095 one-character copies, `y-y-…-y`, all typed over with `zz`: 4,094 copies move, 4,096 spans there are.
        val places = 4095
        val text = (0 until places).joinToString("-") { "y" }
        val ranges = (0 until places).map { 2 * it until 2 * it + 1 }
        val snippet = expand(text, listOf(TestStop(1, ranges), TestStop(0, listOf(text.length until text.length))))
        val batch = Run(text, snippet, batch = true)
        val walk = Run(text, snippet, batch = false)
        for (r in listOf(batch, walk)) {
            r.m.selection = Sel(0, 1)
            r.session.snapshot(r.m)
            r.session.visits = 0
            assertTrue(replaceSelection(r, "zz"))
        }
        val expected = (0 until places).joinToString("-") { "zz" }
        assertEquals(expected, batch.m.text())
        assertEquals(state(walk), state(batch))
        val spans = places + 1
        // The edit's own pass over the spans, and the batch's one pass over the spans and the copies.
        assertTrue("batch visits ${batch.session.visits}", batch.session.visits <= 3L * (spans + places))
        // The one-by-one walk visits every span for every copy (a control that the counter sees the work).
        assertTrue("walk visits ${walk.session.visits}", walk.session.visits >= (places - 1).toLong() * spans)
    }

    /** Selects [caret] the way the view does: the selection, then the session's record of it. */
    private fun place(r: Run, caret: Int) {
        r.m.selection = Sel(caret, caret)
        assertTrue(r.session.onSelection(r.m))
        r.session.snapshot(r.m)
    }

    /**
     * The 4,095-place snippet `ab-ab-…-ab`: one copy in the middle is edited directly by [edit] (it reads
     * [copyAfterEdit] afterwards), then the next keystroke is typed inside the stop's primary. That keystroke
     * rewrites every copy, the edited one of a different length, in one model call within the visit bound,
     * and leaves the state the one-by-one walk leaves.
     */
    private fun keystrokeAfterADirectEdit(copyAfterEdit: String, edit: (Run, Int) -> Unit) {
        val places = 4095
        val text = (0 until places).joinToString("-") { "ab" }
        val ranges = (0 until places).map { 3 * it until 3 * it + 2 }
        val snippet = expand(text, listOf(TestStop(1, ranges), TestStop(0, listOf(text.length until text.length))))
        val batch = Run(text, snippet, batch = true)
        val walk = Run(text, snippet, batch = false)
        val at = 3 * 2000 // a copy in the middle: neither the primary (the first) nor the last
        for (r in listOf(batch, walk)) {
            edit(r, at)
            assertEquals(copyAfterEdit, r.m.textRange(at, at + copyAfterEdit.length))
        }

        place(batch, 1) // inside the primary: the keystroke is typed into the stop
        batch.session.visits = 0
        val batchWrites = batch.m.writes
        assertTrue(typeAtCaret(batch, "Y"))
        assertEquals("the batch writes every copy in one model call", 1L, batch.m.writes - batchWrites)
        val spans = places + 1
        assertTrue("batch visits ${batch.session.visits}", batch.session.visits <= 3L * (spans + places))

        place(walk, 1)
        val walkWrites = walk.m.writes
        assertTrue(typeAtCaret(walk, "Y"))
        assertEquals("the walk writes each copy", (places - 1).toLong(), walk.m.writes - walkWrites)

        assertEquals((0 until places).joinToString("-") { "aYb" }, batch.m.text())
        assertEquals(state(walk), state(batch))
    }

    @Test
    fun aDirectInsertIntoOneCopyLeavesTheNextKeystrokeAsOneModelCall() {
        keystrokeAfterADirectEdit("aXb") { r, at ->
            place(r, at + 1)
            assertTrue(typeAtCaret(r, "X"))
        }
    }

    @Test
    fun aDirectDeleteFromOneCopyLeavesTheNextKeystrokeAsOneModelCall() {
        keystrokeAfterADirectEdit("a") { r, at ->
            place(r, at + 2) // at the end of the copy: the backspace takes its `b`
            r.m.backspace()
            assertTrue(r.session.onEdit(r.m))
        }
    }

    @Test
    fun aRandomFlatSnippetWalksTheSameWithTheBatchAsOneByOne() {
        for (seed in 1..300) {
            val rnd = Random(seed)
            val (text, snippet) = randomSnippet(rnd)
            val batch = Run(text, snippet, batch = true)
            val walk = Run(text, snippet, batch = false)
            assertEquals("seed $seed, start", state(walk), state(batch))
            for (step in 0 until 30) {
                val act = nextAct(rnd, batch)
                val okBatch = apply(batch, act)
                val okWalk = apply(walk, act)
                assertEquals("seed $seed, step $step, $act: still in the snippet", okWalk, okBatch)
                assertEquals("seed $seed, step $step, $act", state(walk), state(batch))
                if (!okBatch) break
            }
        }
    }

    @Test
    fun replaceEachJoinedOnTheFakeRefusesAnOverlapAndChangesNothing() {
        val m = FakeEditorModel("abcd", "a.kt")
        assertThrows(IllegalArgumentException::class.java) {
            m.replaceEachJoined(listOf(Sel(0, 2), Sel(1, 3)), "x")
        }
        assertEquals("abcd", m.text())
        assertEquals(false, m.canUndo)
    }

    private val typed = listOf("a", "bc", "x\ny", "\r\n", "z", "")

    private sealed class Act {
        class Select(val start: Int, val end: Int) : Act() {
            override fun toString() = "select $start..$end"
        }

        class Type(val text: String) : Act() {
            override fun toString() = "type ${text.length} chars"
        }

        class Replace(val text: String) : Act() {
            override fun toString() = "replace the selection with ${text.length} chars"
        }

        object Backspace : Act() {
            override fun toString() = "backspace"
        }
    }

    /** The next user action, chosen on the batch walk (the two walks agree after every action, or the test has failed). */
    private fun nextAct(rnd: Random, r: Run): Act {
        val stops = r.session.walk.filter { it.alive }
        if (stops.isEmpty()) return Act.Backspace
        return when (rnd.nextInt(10)) {
            0, 1 -> stops[rnd.nextInt(stops.size)].primary.let { Act.Select(it.start, it.end) }
            2, 3, 4 -> Act.Type(typed[rnd.nextInt(typed.size)])
            5 -> Act.Replace(typed[rnd.nextInt(typed.size)])
            6 -> Act.Backspace
            else -> rnd.nextInt(r.m.length + 1).let { Act.Select(it, it) }
        }
    }

    /** Applies [act] the way the view does; false when the walk ended. */
    private fun apply(r: Run, act: Act): Boolean = when (act) {
        is Act.Select -> {
            r.m.selection = Sel(act.start, act.end)
            r.session.onSelection(r.m).also { r.session.snapshot(r.m) }
        }
        is Act.Type -> typeAtCaret(r, act.text)
        is Act.Replace -> replaceSelection(r, act.text)
        Act.Backspace -> {
            r.m.backspace()
            r.session.onEdit(r.m)
        }
    }

    /** A flat snippet: one to three stops with one to four copies each, text between them, and a final cursor. */
    private fun randomSnippet(rnd: Random): Pair<String, ExpandedSnippet> {
        val pieces = listOf("", "", " ", "-", "()", "\r\n")
        val stopTexts = listOf("", "a", "bc", "x\ny")
        val stopCount = rnd.nextInt(1, 4)
        // Every copy of a stop shows the stop's text, as the expansion of a body does.
        val textOf = List(stopCount) { stopTexts[rnd.nextInt(stopTexts.size)] }
        val occurrences = ArrayList<Int>() // the stop (1-based) each placeholder in the body is
        for (k in 0 until stopCount) repeat(rnd.nextInt(1, 5)) { occurrences += k + 1 }
        occurrences.shuffle(rnd)
        val text = StringBuilder()
        val ranges = HashMap<Int, MutableList<IntRange>>()
        for (stop in occurrences) {
            text.append(pieces[rnd.nextInt(pieces.size)])
            val at = text.length
            text.append(textOf[stop - 1])
            ranges.getOrPut(stop) { ArrayList() } += at until text.length
        }
        text.append(pieces[rnd.nextInt(pieces.size)])
        val end = text.length
        val stops = (1..stopCount).map { TestStop(it, ranges.getValue(it)) } + TestStop(0, listOf(end until end))
        return text.toString() to expand(text.toString(), stops)
    }
}
