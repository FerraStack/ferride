package dev.ferride.ui

import android.content.Context
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.editor.Sel
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SnippetStore
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every row of the snippet completion popup, of a choice stop's options and of the Insert Snippet
 * picker is a touch target of its own: at least 48 dp tall, and no row's tap area overlaps the next
 * one's. Phone (1080x2400), the intermediate width (700 dp, 1400x2000) and tablet (2560x1600).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SnippetTouchTargetTest {
    @get:Rule
    val compose = createComposeRule()

    private val code = "/// Greets someone.\nfn greet(name: &str) {\n    println!(\"hello, {name}\");\n}\n\n"

    private fun open(file: String, text: String, setup: (WorkbenchState) -> Unit): WorkbenchState {
        val assets = ApplicationProvider.getApplicationContext<Context>().assets
        val store = SnippetStore(
            builtIn = { lang -> runCatching { assets.open("snippets/$lang.json").bufferedReader().use { it.readText() } }.getOrNull() },
            user = { null },
        )
        val state = WorkbenchState(
            FakeWorkspaceBackend(initialFiles = mapOf(file to text)),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(),
        )
        state.snippetLoader = store::forLanguage
        state.start(file)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        compose.runOnIdle { setup(state) }
        compose.waitForIdle()
        return state
    }

    private fun typeAtEnd(s: WorkbenchState, text: String) {
        val tab = s.activeTab!!
        val m = tab.model!!
        for (ch in text) {
            m.selection = Sel.caret(m.length)
            m.insert(ch.toString(), true)
            s.onEditorChanged(tab, true)
        }
    }

    /**
     * The tap areas of the rows tagged [tag], top to bottom: the rectangle a row lays out (a row at the
     * edge of a scrolling list is cut by it in `boundsInRoot`, but its target is the whole row), and
     * what is drawn of the window.
     */
    private fun rows(tag: String): Pair<List<Rect>, Rect> {
        val rows = compose.onAllNodesWithTag(tag).fetchSemanticsNodes()
            .map { Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat())) }
            .sortedBy { it.top }
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        return rows to root
    }

    private fun assertTargets(tag: String, atLeast: Int) {
        val dp = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density
        val (rows, root) = rows(tag)
        assertTrue("at least $atLeast rows of $tag are on screen, found ${rows.size}", rows.size >= atLeast)
        rows.forEachIndexed { i, r ->
            assertTrue("$tag row $i is ${r.height / dp} dp tall", r.height >= 48f * dp - 1f)
            assertTrue("$tag row $i is inside the window: $r in $root", r.left >= root.left && r.right <= root.right)
        }
        // The rows that are whole on screen lie inside the window (a row cut by its list is checked above).
        rows.take(atLeast).forEachIndexed { i, r ->
            assertTrue("$tag row $i is inside the window: $r in $root", r.top >= root.top && r.bottom <= root.bottom)
        }
        rows.zipWithNext().forEachIndexed { i, (a, b) ->
            assertTrue("$tag rows $i and ${i + 1} overlap: ${a.bottom} > ${b.top}", b.top >= a.bottom - 1f)
        }
        assertEquals("one tap area per row, none shared", rows.size, rows.map { it.top }.distinct().size)
    }

    private fun completion() = open("src/lib.rs", code) {
        typeAtEnd(it, "f")
        assertEquals(4, it.lsp.completionPopup!!.filteredItems.size)
    }

    private fun choice() = open("notes.md", "# Todo\n\n") {
        val task = it.snippetsFor(it.activeTab).first { s -> s.prefixes.contains("task") }
        it.activeModel!!.let { m -> m.selection = Sel.caret(m.length) }
        it.insertSnippet(task)
        assertEquals(2, it.lsp.completionPopup!!.filteredItems.size)
    }

    private fun picker(): WorkbenchState = open("src/lib.rs", code) { it.commands.get(CommandIds.INSERT_SNIPPET)!!.run() }

    /**
     * What the Insert Snippet list shows of each row it has composed: a row is whole (its visible part is
     * its laid-out height) or not on screen at all, never a cut one, and its hit area and its label are
     * the same. `boundsInRoot` is what the list lets through, so a row it clips is shorter than its size.
     */
    private fun assertWholeRows(state: WorkbenchState, where: String) {
        val list = compose.onNodeWithTag("palette-list").fetchSemanticsNode().boundsInRoot
        val rows = compose.onAllNodesWithTag("palette-row").fetchSemanticsNodes()
        val whole = rows.filter { it.boundsInRoot.height > 0.5f }
        assertTrue("$where: whole rows on screen, ${rows.size} composed", whole.size >= 5)
        for (row in rows) {
            val seen = row.boundsInRoot.height
            val laid = row.size.height.toFloat()
            assertTrue("$where: a row shows $seen of $laid px", seen <= 0.5f || seen >= laid - 0.5f)
            if (seen > 0.5f) {
                assertTrue("$where: a row leaves the list: ${row.boundsInRoot} in $list", row.boundsInRoot.top >= list.top - 0.5f && row.boundsInRoot.bottom <= list.bottom + 0.5f)
            }
        }
        // The labels too: each one drawn is whole, inside its row.
        val labels = state.snippetPick().items().map { it.label }.toSet()
        var drawn = 0
        for (label in labels) {
            for (node in compose.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes()) {
                val seen = node.boundsInRoot.height
                if (seen <= 0.5f) continue
                drawn++
                assertTrue("$where: the label \"$label\" is cut: $seen of ${node.size.height} px", seen >= node.size.height - 0.5f)
            }
        }
        assertTrue("$where: labels are drawn, $drawn", drawn >= 5)
    }

    private fun assertListFitsWholeRows() {
        val state = picker()
        val total = state.snippetPick().items().size
        assertTrue("the built-in Rust list scrolls: $total rows", total >= 10)
        assertWholeRows(state, "initial")
        for (index in listOf(3, total / 2, total - 1)) {
            compose.onNodeWithTag("palette-list").performScrollToIndex(index)
            compose.waitForIdle()
            assertWholeRows(state, "scrolled to row $index")
        }
        // At the end the last row is on screen, whole.
        val last = state.snippetPick().items().last().label
        assertTrue(
            "the last row, \"$last\", is drawn whole at the end",
            compose.onAllNodesWithText(last, useUnmergedTree = true).fetchSemanticsNodes()
                .any { it.boundsInRoot.height >= it.size.height - 0.5f && it.boundsInRoot.height > 0.5f },
        )
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phonePickerListShowsWholeRows() = assertListFitsWholeRows()

    @Test @Config(qualifiers = "w700dp-h1000dp-xhdpi")
    fun middlePickerListShowsWholeRows() = assertListFitsWholeRows()

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletPickerListShowsWholeRows() = assertListFitsWholeRows()

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneCompletionRows() { completion(); assertTargets("completion-row", 4) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneChoiceRows() { choice(); assertTargets("completion-row", 2) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phonePickerRows() { picker(); assertTargets("palette-row", 5) }

    @Test @Config(qualifiers = "w700dp-h1000dp-xhdpi")
    fun middleCompletionRows() { completion(); assertTargets("completion-row", 4) }

    @Test @Config(qualifiers = "w700dp-h1000dp-xhdpi")
    fun middleChoiceRows() { choice(); assertTargets("completion-row", 2) }

    @Test @Config(qualifiers = "w700dp-h1000dp-xhdpi")
    fun middlePickerRows() { picker(); assertTargets("palette-row", 5) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletCompletionRows() { completion(); assertTargets("completion-row", 4) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletChoiceRows() { choice(); assertTargets("completion-row", 2) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletPickerRows() { picker(); assertTargets("palette-row", 5) }
}
