package dev.ferride.ui

import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.ferride.editor.CodeEditorView
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SampleProject
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Frames of the docked Markdown preview at 840 dp (where the side bar starts to dock), 900 dp,
 * 1000 dp and 1280 dp, in both themes: the rendered document above and below the fold, and a
 * 24-column table at its first and last column.
 *
 * A frame is captured only when no line of text anywhere in the window, the editor's rows included,
 * is partly visible. To get there the window's height is trimmed by a few dp (and, for the table's
 * last column, its sideways scroll backed off); the width is always the real one.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
class MarkdownPreviewFramesTest {
    @get:Rule
    val compose = createComposeRule()

    /** The workbench's height; unspecified fills the window. */
    private var frameHeight by mutableStateOf(Dp.Unspecified)
    private var fullHeight = Dp.Unspecified
    private lateinit var state: WorkbenchState

    /** One wrapping of a preview text: line indexes mean nothing across different line counts. */
    private data class Wrapping(val text: String, val lines: Int)

    /** The lines that hold ink, and those some captured frame showed whole. */
    private val inked = HashMap<Wrapping, MutableSet<Int>>()
    private val shown = HashMap<Wrapping, MutableSet<Int>>()

    /** Opens [file] with its preview docked to the side; word wrap is on, so no editor line runs off sideways. */
    private fun open(file: String, markdown: String, heading: String, dark: Boolean) {
        val backend = FakeWorkspaceBackend(initialFiles = SampleProject.files + (file to markdown))
        state = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore("""{ "editor.wordWrap": "on" }"""),
        )
        state.systemDark = dark
        state.start("src/main.rs")
        state.toggleDir("${backend.root}/src")
        state.openFile("${backend.root}/$file", preview = false)
        compose.setContent {
            val sized = if (frameHeight == Dp.Unspecified) Modifier else Modifier.height(frameHeight)
            FerrideWorkbench(state, sized.testTag(FRAME), imeVisible = false, hardwareKeyboard = false)
        }
        compose.waitForIdle()
        fullHeight = compose.onRoot().getBoundsInRoot().height
        assertTrue("this width docks the side bar", state.sideBarDocked)
        compose.runOnIdle { state.openMarkdownPreview(toSide = true) }
        compose.waitUntil(10_000) { compose.onAllNodes(inPreview(heading)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun inPreview(text: String): SemanticsMatcher = hasText(text) and hasAnyAncestor(hasTestTag(MARKDOWN_PREVIEW_TAG))

    private fun closeExplorer() {
        compose.runOnIdle { state.sideBarVisible = false }
        compose.waitForIdle()
    }

    // ----- scroll positions ----------------------------------------------------------

    private fun scrollPreviewTo(end: Boolean) {
        if (end) {
            compose.onNodeWithTag(MARKDOWN_PREVIEW_TAG).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, FAR) }
        } else {
            compose.onNodeWithTag(MARKDOWN_PREVIEW_TAG).performScrollToIndex(0)
        }
        compose.waitForIdle()
    }

    private fun scrollTable(px: Float) {
        compose.onNodeWithTag(MARKDOWN_TABLE_TAG).performSemanticsAction(SemanticsActions.ScrollBy) { it(px, 0f) }
        compose.waitForIdle()
    }

    /** The table at its first column, or [back] dp short of its last. */
    private fun tableAt(end: Boolean, back: Int = 0) {
        scrollTable(if (end) FAR else -FAR)
        if (back > 0) scrollTable(-with(compose.density) { back.dp.toPx() })
    }

    // ----- what is on screen ----------------------------------------------------------

    private class Line(
        val wrapping: Wrapping,
        val index: Int,
        val text: String,
        val box: Rect,
        val view: Rect,
        val ellipsized: Boolean,
        val preview: Boolean,
    ) {
        val whole get() = !ellipsized && box.left >= view.left - SLACK && box.top >= view.top - SLACK &&
            box.right <= view.right + SLACK && box.bottom <= view.bottom + SLACK
        val hidden get() = minOf(box.right, view.right) - maxOf(box.left, view.left) <= SLACK ||
            minOf(box.bottom, view.bottom) - maxOf(box.top, view.top) <= SLACK

        override fun toString() = "'$text' at $box in $view${if (ellipsized) " (ellipsized)" else ""}"
    }

    private fun SemanticsNode.isInPreview(): Boolean =
        generateSequence(this) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == MARKDOWN_PREVIEW_TAG }

    /** Every line of every text node, measured from its text range, with the area its containers leave visible. */
    private fun textLines(): List<Line> {
        val hasLayout = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        return compose.onAllNodes(hasLayout, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
            val layout = results.first()
            val all = layout.layoutInput.text.text
            val at = node.positionInRoot
            val preview = node.isInPreview()
            (0 until layout.lineCount).mapNotNull { i ->
                val text = all.substring(layout.getLineStart(i), layout.getLineEnd(i, visibleEnd = true))
                if (text.isBlank()) return@mapNotNull null
                val box = Rect(
                    at.x + layout.getLineLeft(i),
                    at.y + layout.getLineTop(i),
                    at.x + layout.getLineRight(i),
                    at.y + layout.getLineBottom(i),
                )
                Line(Wrapping(all.trimEnd(), layout.lineCount), i, text, box, node.boundsInRoot, layout.isLineEllipsized(i), preview)
            }
        }
    }

    /** The editor draws its own text: its bottom edge must fall between rows' glyphs, not through them. */
    private fun cutEditorRow(): String? {
        val view = state.editor as CodeEditorView
        val row = view.textLineHeightPx
        if (view.visualRowCount * row <= view.height) return null
        val into = view.height % row
        // Each row is 1.35 times its glyphs' height, so about an eighth above and below them is blank.
        return if (into > row * 0.12f && into < row * 0.88f) "editor row cut $into px into $row" else null
    }

    private fun cutText(): List<String> =
        textLines().filter { !it.whole && !it.hidden }.map { it.toString() } + listOfNotNull(cutEditorRow())

    /**
     * Captures `<name>.png` at the tallest height (at most [MAX_TRIM] dp short of the window) and the
     * first of [positions] that leave no text partly visible.
     */
    private fun capture(name: String, vararg positions: () -> Unit) {
        var cuts = emptyList<String>()
        for (trim in 0..MAX_TRIM) {
            frameHeight = fullHeight - trim.dp
            compose.waitForIdle()
            for (position in positions) {
                position()
                cuts = cutText()
                if (cuts.isEmpty()) {
                    for (line in textLines().filter { it.preview }) {
                        inked.getOrPut(line.wrapping) { HashSet() }.add(line.index)
                        if (line.whole) shown.getOrPut(line.wrapping) { HashSet() }.add(line.index)
                    }
                    compose.onNodeWithTag(FRAME).captureRoboImage("build/outputs/roborazzi/$name.png")
                    return
                }
            }
        }
        throw AssertionError("$name: text is partly visible at every height tried; last: $cuts")
    }

    /** Each of [texts] was in the preview, and every one of its lines was whole in some captured frame. */
    private fun assertShownWhole(texts: List<String>) {
        val missing = texts.filter { text ->
            inked.none { (wrapping, lines) -> wrapping.text == text && shown[wrapping].orEmpty().containsAll(lines) }
        }
        assertTrue("never whole in a captured frame: $missing (seen: ${shown.keys})", missing.isEmpty())
    }

    // ----- the rendered document ------------------------------------------------------

    /** The docked pane's title and both close actions (the editor title's and the pane's own) are whole. */
    private fun assertPaneChrome() {
        val root = compose.onNodeWithTag(FRAME)
        compose.onNodeWithText("Preview NOTES.md").assertWhole(root)
        val closes = compose.onAllNodesWithContentDescription("Close Preview to the Side")
        check(closes.fetchSemanticsNodes().size == 2) { "title action and pane close button" }
        for (i in 0 until 2) closes[i].assertWhole(root, text = false)
    }

    /**
     * Above and below the fold. A pane too narrow for the three-column table adds either the table
     * scrolled to its end ([tableEnd]) or, where no sideways position shows it without cutting the
     * first column's words, the same document with the Explorer closed ([widePane]).
     */
    private fun side(prefix: String, dark: Boolean, tableEnd: Boolean = false, widePane: Boolean = false) {
        val theme = if (dark) "dark" else "light"
        open("NOTES.md", MARKDOWN_SAMPLE, MARKDOWN_HEADING, dark)
        capture("${prefix}_markdown_preview_side_$theme", { scrollPreviewTo(end = false) })
        assertPaneChrome()
        capture("${prefix}_markdown_preview_side_end_$theme", { scrollPreviewTo(end = true) })
        if (tableEnd) {
            capture("${prefix}_markdown_preview_side_table_end_$theme", { scrollPreviewTo(end = true); tableAt(end = true) })
        }
        if (widePane) {
            closeExplorer()
            capture("${prefix}_markdown_preview_side_wide_pane_$theme", { scrollPreviewTo(end = true) })
        }
        assertShownWhole(NOTES_TEXTS)
    }

    @Test @Config(qualifiers = W840)
    fun sideAt840Dark() = side("docked840", dark = true, tableEnd = true)

    @Test @Config(qualifiers = W840)
    fun sideAt840Light() = side("docked840", dark = false, tableEnd = true)

    @Test @Config(qualifiers = W900)
    fun sideAt900Dark() = side("docked", dark = true, widePane = true)

    @Test @Config(qualifiers = W900)
    fun sideAt900Light() = side("docked", dark = false, widePane = true)

    @Test @Config(qualifiers = W1000)
    fun sideAt1000Dark() = side("docked1000", dark = true)

    @Test @Config(qualifiers = W1000)
    fun sideAt1000Light() = side("docked1000", dark = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun sideAt1280Dark() = side("tablet", dark = true)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun sideAt1280Light() = side("tablet", dark = false)

    // ----- a 24-column table ----------------------------------------------------------

    /**
     * The table's first and last columns. At 900 and 1280 dp the Explorer is closed: with it open the
     * pane's edge falls inside a neighbouring cell's word.
     */
    private fun table(prefix: String, dark: Boolean, explorer: Boolean) {
        val theme = if (dark) "dark" else "light"
        open("WIDE.md", wideTableMarkdown(), "Wide table", dark)
        if (!explorer) closeExplorer()
        capture("${prefix}_markdown_table_start_$theme", { tableAt(end = false) })
        assertShownWhole(listOf("Wide table", "Col00", "value00", WIDE_TABLE_LONG_CELL))
        // The last column need not be flush with the pane's edge: back off a little if that frees a neighbour.
        val ends = Array(MAX_BACK + 1) { back -> { tableAt(end = true, back = back) } }
        capture("${prefix}_markdown_table_end_$theme", *ends)
        assertShownWhole(listOf("Col23", "value23", "x23"))
    }

    @Test @Config(qualifiers = W840)
    fun tableAt840Dark() = table("docked840", dark = true, explorer = true)

    @Test @Config(qualifiers = W840)
    fun tableAt840Light() = table("docked840", dark = false, explorer = true)

    @Test @Config(qualifiers = W900)
    fun tableAt900Dark() = table("docked", dark = true, explorer = false)

    @Test @Config(qualifiers = W900)
    fun tableAt900Light() = table("docked", dark = false, explorer = false)

    @Test @Config(qualifiers = W1000)
    fun tableAt1000Dark() = table("docked1000", dark = true, explorer = true)

    @Test @Config(qualifiers = W1000)
    fun tableAt1000Light() = table("docked1000", dark = false, explorer = true)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tableAt1280Dark() = table("tablet", dark = true, explorer = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tableAt1280Light() = table("tablet", dark = false, explorer = false)

    private companion object {
        const val FRAME = "markdown-frame"

        /** Rounding of text positions to pixels. */
        const val SLACK = 1f

        /** More than any scroll range here. */
        const val FAR = 100_000f

        const val MAX_TRIM = 120
        const val MAX_BACK = 30

        const val W840 = "w840dp-h640dp-normal-notround-any-land-xhdpi-finger-keyssoft-nokeys-navhidden-nonav"
        const val W900 = "w900dp-h640dp-normal-notround-any-land-xhdpi-finger-keyssoft-nokeys-navhidden-nonav"
        const val W1000 = "w1000dp-h640dp-normal-notround-any-land-xhdpi-finger-keyssoft-nokeys-navhidden-nonav"

        /** Every piece of text [MARKDOWN_SAMPLE] renders (list markers aside). */
        val NOTES_TEXTS = listOf(
            "Ferride notes",
            "A phone-first editor with VS Code muscle memory. Run cargo test before pushing; see the guide.",
            "🖼 Build status",
            "Todo", "Selection handles", "Split editor", "Plain item", "nested step", "another step",
            "Quotes render with a bar on the left.",
            "fn main() {\n    println!(\"hello\");\n}",
            "Feature", "Phone", "Tablet", "Minimap", "off", "on", "Split", "no", "yes",
            "Done.",
        )
    }
}
