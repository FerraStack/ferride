package dev.ferride.ui

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.toSize
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SnippetStore
import dev.ferride.workbench.WorkbenchState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 700dp wide (1400x2000 px). */
private const val MIDDLE_700 = "w700dp-h1000dp-xhdpi"

/** Between the phone and the 700dp width (1200x1920 px). */
private const val MIDDLE_600 = "w600dp-h960dp-xhdpi"

/** Between the 700dp width and the tablet (1680x1800 px). */
private const val MIDDLE_840 = "w840dp-h900dp-xhdpi"

/** A window so short that the list holds an even number of rows. */
private const val SHORT_840 = "w840dp-h480dp-xhdpi"

/**
 * The Insert Snippet list scrolled by touch (injected pointer events, so the drag, the fling and the
 * snap run as they do under a finger) and left to come to rest: at the bottom end, at the top end and
 * in between. At every rest the rows tile the list's viewport, whole, and every glyph of every row is
 * inside its row and the viewport, so nothing is cut under an edge. Frames of the two ends are
 * recorded in light and dark.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SnippetListScrollTest {
    @get:Rule
    val compose = createComposeRule()

    private val code = "/// Greets someone.\nfn greet(name: &str) {\n    println!(\"hello, {name}\");\n}\n\n"

    /** Enough rows of the user's own that a fling has somewhere to go; descenders and tall letters in each. */
    private val userSnippets: String = (1..40).joinToString(",", "{", "}") { i ->
        val n = "%02d".format(java.util.Locale.US, i)
        """"Jiggly $n": {"prefix": "qgy$n", "body": "x", "description": "Typography Äj $n"}"""
    }

    private lateinit var labels: List<String>

    private fun openPicker(dark: Boolean): WorkbenchState {
        val assets = ApplicationProvider.getApplicationContext<Context>().assets
        val store = SnippetStore(
            builtIn = { lang -> runCatching { assets.open("snippets/$lang.json").bufferedReader().use { it.readText() } }.getOrNull() },
            user = { lang -> userSnippets.takeIf { lang == "rust" } },
        )
        val state = WorkbenchState(
            FakeWorkspaceBackend(initialFiles = mapOf("src/lib.rs" to code)),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(),
        )
        state.snippetLoader = store::forLanguage
        state.systemDark = dark
        state.start("src/lib.rs")
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        compose.runOnIdle { state.commands.get(CommandIds.INSERT_SNIPPET)!!.run() }
        compose.waitForIdle()
        labels = state.snippetPick().items().map { it.label }
        assertEquals("the built-in list and the user's 40", 51, labels.size)
        return state
    }

    /** A node's whole laid-out box, whatever its ancestors cut off it. */
    private fun SemanticsNode.laidOut(): Rect = size.toSize().toRect().translate(positionInRoot)

    private fun viewport(): Rect = compose.onNodeWithTag("palette-list").fetchSemanticsNode().laidOut()

    private fun rowNodes(): List<SemanticsNode> {
        val view = viewport()
        return compose.onAllNodesWithTag("palette-row").fetchSemanticsNodes()
            // A row that has scrolled out can stay in the tree, unplaced, where it was last drawn.
            .filter { it.layoutInfo.isPlaced }
            .filter { it.laidOut().let { r -> r.bottom > view.top + 0.5f && r.top < view.bottom - 0.5f } }
            .sortedBy { it.positionInRoot.y }
    }

    private fun textNodes(): List<SemanticsNode> = compose.onAllNodes(
        hasAnyAncestor(hasTestTag("palette-row")) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
        useUnmergedTree = true,
    ).fetchSemanticsNodes().filter { node -> generateSequence(node.layoutInfo) { it.parentInfo }.all { it.isPlaced } }

    private fun SemanticsNode.layoutResult(): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
        return out.single()
    }

    /** The labels of the rows on screen, top to bottom, with where each one is: what "at rest" compares. */
    private fun shown(): List<Pair<String, Float>> {
        val view = viewport()
        val known = labels.toSet()
        return textNodes()
            .filter { it.laidOut().let { r -> r.bottom > view.top && r.top < view.bottom } }
            .mapNotNull { node -> node.layoutResult().layoutInput.text.text.takeIf { it in known }?.let { it to node.positionInRoot.y } }
            .sortedBy { it.second }
    }

    private fun firstShown(): Int = labels.indexOf(shown().first().first)

    private fun assertInside(what: String, inner: Rect, outer: Rect) {
        assertTrue(
            "$what is cut: $inner is not inside $outer",
            inner.left >= outer.left - 0.5f && inner.right <= outer.right + 0.5f &&
                inner.top >= outer.top - 0.5f && inner.bottom <= outer.bottom + 0.5f,
        )
    }

    /**
     * The rows on screen are whole and tile the list's viewport from its top edge to its bottom edge, and
     * every glyph of their texts is inside its row and the viewport. Returns how many rows there are.
     */
    private fun assertWholeRowsAndGlyphs(where: String): Int {
        val view = viewport()
        assertInside("$where: the list", view, compose.onRoot().fetchSemanticsNode().boundsInRoot)
        val rows = rowNodes()
        assertTrue("$where: rows on screen: ${rows.size}", rows.size >= 4)
        rows.forEachIndexed { i, row -> assertInside("$where: row $i", row.laidOut(), view) }
        assertEquals("$where: the first row starts at the list's top edge", view.top, rows.first().laidOut().top, 0.5f)
        assertEquals("$where: the last row ends at the list's bottom edge", view.bottom, rows.last().laidOut().bottom, 0.5f)
        rows.zipWithNext().forEach { (a, b) -> assertEquals("$where: rows follow each other", a.laidOut().bottom, b.laidOut().top, 0.5f) }

        val texts = textNodes()
        var glyphs = 0
        var checked = 0
        for ((i, row) in rows.withIndex()) {
            val box = row.laidOut()
            val inRow = texts.filter { it.positionInRoot.y >= box.top - 0.5f && it.positionInRoot.y < box.bottom - 0.5f }
            assertTrue("$where: row $i shows its label and description, ${inRow.size} texts", inRow.size >= 2)
            for (node in inRow) {
                val layout = node.layoutResult()
                val text = layout.layoutInput.text.text
                assertTrue("$where: \"$text\" is cut short", !layout.isCutShort() && !layout.didOverflowHeight)
                for (offset in text.indices) {
                    val glyph = layout.getBoundingBox(offset).translate(node.positionInRoot)
                    assertInside("$where: glyph $offset of \"$text\" in its row", glyph, box)
                    assertInside("$where: glyph $offset of \"$text\" in the list", glyph, view)
                    glyphs++
                }
                // What the ancestors let through is the whole text box.
                assertInside("$where: the box of \"$text\" after clipping", node.laidOut(), node.boundsInRoot)
                checked++
            }
        }
        assertTrue("$where: texts and glyphs were measured: $checked, $glyphs", checked >= 2 * rows.size && glyphs > 5 * rows.size)
        return rows.size
    }

    private fun touch(block: TouchInjectionScope.() -> Unit) {
        compose.onNodeWithTag("palette-list").performTouchInput(block)
        compose.waitForIdle()
    }

    private fun rowHeight(): Float = rowNodes().first().size.height.toFloat()

    /** A quick swipe of [rows] rows' length: the finger leaves while moving, so the list flings on. */
    private fun fling(up: Boolean, rows: Int = 3) {
        val travel = rowHeight() * rows
        touch {
            val from = if (up) height * 0.85f else height * 0.15f
            val to = if (up) from - travel else from + travel
            swipe(Offset(centerX, from), Offset(centerX, to), durationMillis = 100)
        }
    }

    /** A drag of [rows] rows (not a whole number of them) that stops before the finger lifts: no fling. */
    private fun drag(rows: Float) {
        val travel = rowHeight() * rows
        touch {
            val from = if (travel > 0) height * 0.85f else height * 0.15f
            down(Offset(centerX, from))
            repeat(10) { moveBy(Offset(0f, -travel / 10), delayMillis = 40) }
            repeat(5) { moveBy(Offset.Zero, delayMillis = 100) }
            up()
        }
    }

    /** At rest: more time on the clock moves nothing. */
    private fun assertAtRest(where: String) {
        val before = shown()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals("$where: the list is still moving", before, shown())
    }

    /** Flings until a further fling moves nothing; every rest on the way is checked. */
    private fun flingToEnd(up: Boolean, where: String) {
        var previous = shown()
        for (n in 1..40) {
            fling(up)
            assertAtRest("$where, fling $n")
            assertWholeRowsAndGlyphs("$where, fling $n")
            val now = shown()
            if (now.size == previous.size && now.indices.all { now[it].first == previous[it].first && abs(now[it].second - previous[it].second) < 0.5f }) return
            previous = now
        }
        throw AssertionError("$where: no end after 40 flings, at ${shown()}")
    }

    private fun capture(name: String, dark: Boolean) =
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png")

    private fun scrollsToBothEnds(size: String, dark: Boolean, evenRows: Boolean = false) {
        val state = openPicker(dark)
        val count = assertWholeRowsAndGlyphs("initial")
        if (evenRows) assertEquals("this window holds an even number of rows: $count", 0, count % 2)
        assertEquals(0, firstShown())

        // One fling from the top carries on past the finger's own travel (three rows): the fling ran.
        fling(up = true)
        assertAtRest("after the first fling")
        assertWholeRowsAndGlyphs("after the first fling")
        val flung = firstShown()
        assertTrue("a fling moves further than the 3 rows the finger travelled: first row is $flung", flung > 3)

        // Slow drags that stop between two rows: the list settles on whole rows, in both directions.
        for (rows in listOf(2.4f, -1.6f, 1.3f)) {
            val before = firstShown()
            drag(rows)
            assertAtRest("after a drag of $rows rows")
            assertWholeRowsAndGlyphs("after a drag of $rows rows")
            assertTrue("a drag of $rows rows moved the list from row $before", firstShown() != before)
        }

        flingToEnd(up = true, "to the bottom")
        assertEquals("the last snippet is on screen at the bottom end", labels.last(), shown().last().first)
        assertWholeRowsAndGlyphs("at the bottom end")
        capture("${size}_insert_snippet_scrolled_bottom", dark)

        flingToEnd(up = false, "to the top")
        assertEquals("the first snippet is on screen at the top end", labels.first(), shown().first().first)
        assertWholeRowsAndGlyphs("at the top end")
        // Flung back, not left where it started: the frame is of a scrolled list that came to rest.
        capture("${size}_insert_snippet_scrolled_top", dark)

        // The swipes were scrolls: none of them tapped a row.
        assertTrue(state.paletteOpen)
        assertNotNull(state.quickPick)
        assertTrue("rows are touch targets", rowHeight() >= (48 * ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density).roundToInt() - 1)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneLight() = scrollsToBothEnds("phone", dark = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneDark() = scrollsToBothEnds("phone", dark = true)

    @Test @Config(qualifiers = MIDDLE_600)
    fun w600Light() = scrollsToBothEnds("w600", dark = false)

    @Test @Config(qualifiers = MIDDLE_600)
    fun w600Dark() = scrollsToBothEnds("w600", dark = true)

    @Test @Config(qualifiers = MIDDLE_700)
    fun middleLight() = scrollsToBothEnds("middle", dark = false)

    @Test @Config(qualifiers = MIDDLE_700)
    fun middleDark() = scrollsToBothEnds("middle", dark = true)

    @Test @Config(qualifiers = MIDDLE_840)
    fun w840Light() = scrollsToBothEnds("w840", dark = false)

    @Test @Config(qualifiers = MIDDLE_840)
    fun w840Dark() = scrollsToBothEnds("w840", dark = true)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletLight() = scrollsToBothEnds("tablet", dark = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletDark() = scrollsToBothEnds("tablet", dark = true)

    @Test @Config(qualifiers = SHORT_840)
    fun shortWindowLight() = scrollsToBothEnds("short", dark = false, evenRows = true)

    @Test @Config(qualifiers = SHORT_840)
    fun shortWindowDark() = scrollsToBothEnds("short", dark = true, evenRows = true)
}
