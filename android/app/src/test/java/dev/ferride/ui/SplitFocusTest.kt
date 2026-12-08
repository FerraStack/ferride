package dev.ferride.ui

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.editor.CodeEditorView
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Two editor groups in the real workbench: the keyboard, the document's selection and the commands
 * follow the group the user moved to (Ctrl+1 / Ctrl+2, a tab tap, the Settings page's JSON button).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
class SplitFocusTest {
    @get:Rule
    val compose = createComposeRule()

    private val backend = FakeWorkspaceBackend()
    private val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
    private val root get() = backend.root

    private fun boot() {
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        state.openFile("$root/src/main.rs", preview = false)
        state.openFile("$root/README.md", preview = false)
        compose.waitForIdle()
    }

    private fun editorOf(group: Int) = state.groups[group].editor as CodeEditorView

    /** What a keyboard attached to the view that has the Android focus would type. */
    private fun type(text: String) {
        val focused = state.groups.indices.map(::editorOf).filter { it.hasFocus() }
        assertEquals("exactly one editor holds the keyboard", 1, focused.size)
        assertTrue(focused.single().onCreateInputConnection(EditorInfo()).commitText(text, 1))
        compose.waitForIdle()
    }

    /** Where the keyboard and the focus request stand, for assertion messages. */
    private fun focusState() = "active=${state.activeGroupIndex} editorFocused=${state.editorFocused} " +
        "pending=${state.editorFocusPending} focus0=${editorOf(0).hasFocus()} focus1=${editorOf(1).hasFocus()} " +
        "shown0=${editorOf(0).isShown} attached0=${editorOf(0).isAttachedToWindow}"

    private fun textOf(name: String) =
        state.allTabs.first { it.name == name }.model!!.text()

    @Test
    fun typingFollowsCtrlOneCtrlTwoAndATabTap() {
        boot()
        state.splitEditor() // group 1: README.md (a second view of it)
        state.openFile("$root/web/app.ts", preview = false) // group 1: app.ts is active
        compose.waitForIdle()
        val readme = textOf("README.md")
        val app = textOf("app.ts")
        val main = textOf("main.rs")
        assertEquals(1, state.activeGroupIndex)
        editorOf(1).requestFocus()
        compose.waitForIdle()
        assertTrue(state.editorFocused)

        // Ctrl+1: the first group (README.md) takes the keyboard.
        assertTrue(state.commands.execute(CommandIds.FOCUS_FIRST_GROUP))
        compose.waitForIdle()
        assertTrue(focusState(), editorOf(0).hasFocus())
        assertFalse(focusState(), editorOf(1).hasFocus())
        type("Z")
        assertEquals("Z$readme", textOf("README.md"))
        assertEquals("the other group's file is untouched", app, textOf("app.ts"))
        assertEquals(editorOf(0).shownSelection(), state.activeModel!!.selection)

        // Ctrl+2: the second group (app.ts).
        assertTrue(state.commands.execute(CommandIds.FOCUS_SECOND_GROUP))
        compose.waitForIdle()
        assertTrue(focusState(), editorOf(1).hasFocus())
        type("Q")
        assertEquals("Q$app", textOf("app.ts"))
        assertEquals("Z$readme", textOf("README.md"))

        // A tap on main.rs's tab in the first group (what the tab's click does).
        state.selectTab(state.groups[0].tabs.indexOfFirst { it.name == "main.rs" }, state.groups[0])
        compose.waitForIdle()
        assertEquals(0, state.activeGroupIndex)
        assertTrue(focusState(), editorOf(0).hasFocus())
        assertFalse(focusState(), editorOf(1).hasFocus())
        type("T")
        assertEquals("T$main", textOf("main.rs"))
        assertEquals("Q$app", textOf("app.ts"))
        // The Status Bar and LSP read the active model's caret: it is the first group's.
        assertEquals(editorOf(0).shownSelection(), state.activeModel!!.selection)
    }

    @Test
    fun theKeyboardStaysPutWhenNoEditorHadIt() {
        boot()
        state.splitEditor()
        compose.waitForIdle()
        editorOf(1).requestFocus()
        compose.waitForIdle()
        assertTrue(editorOf(1).hasFocus())
        // The keyboard belongs to a text field elsewhere (the Find box, say): no editor claims it.
        state.editorFocused = false
        state.focusGroup(0)
        compose.waitForIdle()
        assertFalse("no editor held the keyboard, so the first group's editor does not take it", editorOf(0).hasFocus())
        assertFalse("the unfocused group's editor never keeps the keyboard", editorOf(1).hasFocus())
        assertFalse(state.editorFocusPending)
    }

    /** A key from a hardware keyboard, through the window to whatever holds the Android focus. */
    private fun press(editor: CodeEditorView) {
        editor.rootView.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z))
        compose.waitForIdle()
    }

    private fun execute(command: String) {
        assertTrue(state.commands.execute(command))
        compose.waitForIdle()
    }

    private fun assertKeyboardReleased(editor: CodeEditorView, page: TabKind) {
        assertEquals("$page: the page's group stays focused", 0, state.activeGroupIndex)
        assertFalse("$page: the other group's editor lets go", editor.hasFocus())
        assertFalse(state.editorFocused)
        assertFalse(state.editorFocusPending)
        val before = textOf("app.ts")
        press(editor)
        assertEquals("$page: typing does not reach the other group's file", before, textOf("app.ts"))
    }

    /** The first group shows pages without an editor while the second group's editor has the keyboard. */
    private fun pagesWithoutAnEditor(touchMode: Boolean) {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(touchMode)
        boot()
        state.splitEditor()
        state.openFile("$root/web/app.ts", preview = false) // group 1: app.ts
        state.focusGroup(0)
        state.openSettings()
        state.openWelcome()
        state.selectTab(state.groups[0].tabs.indexOfFirst { it.name == "README.md" })
        state.openMarkdownPreview(toSide = false)
        state.focusGroup(1)
        compose.waitForIdle()
        val editor = editorOf(1)
        editor.requestFocus()
        compose.waitForIdle()
        for (page in listOf(TabKind.Settings, TabKind.Welcome, TabKind.MarkdownPreview)) {
            assertTrue("$page: starts in the second group", editor.isFocused)
            val before = textOf("app.ts")
            press(editor)
            assertNotEquals("control: the key types while its group is focused", before, textOf("app.ts"))
            // A tap on the page's tab in the first group.
            state.selectTab(state.groups[0].tabs.indexOfFirst { it.kind == page }, state.groups[0])
            compose.waitForIdle()
            assertKeyboardReleased(editor, page)
            execute(CommandIds.FOCUS_SECOND_GROUP)
            assertTrue("$page: Ctrl+2 gives the keyboard back", editor.isFocused)
            // Ctrl+1 with the page already on screen.
            execute(CommandIds.FOCUS_FIRST_GROUP)
            assertKeyboardReleased(editor, page)
            execute(CommandIds.FOCUS_SECOND_GROUP)
        }
    }

    @Test
    fun aPageWithoutAnEditorTakesTheKeyboardFromTheOtherGroup() = pagesWithoutAnEditor(touchMode = false)

    @Test
    fun aPageWithoutAnEditorTakesTheKeyboardFromTheOtherGroupInTouchMode() = pagesWithoutAnEditor(touchMode = true)

    @Test
    fun splittingHandsTheKeyboardToTheNewGroup() {
        boot()
        editorOf(0).requestFocus()
        compose.waitForIdle()
        state.splitEditor()
        compose.waitForIdle()
        assertTrue(focusState(), editorOf(1).isFocused)
        assertFalse(focusState(), editorOf(0).hasFocus())
    }

    @Test
    fun mergingTheGroupsKeepsTheKeyboardOnTheFocusedFile() {
        boot()
        state.splitEditor()
        state.openFile("$root/web/app.ts", preview = false) // only in the second group
        compose.waitForIdle()
        editorOf(1).requestFocus()
        compose.waitForIdle()
        val app = textOf("app.ts")
        state.compactWindow = true // a rotation to portrait
        compose.waitForIdle()
        assertEquals(1, state.groups.size)
        assertTrue(state.editorFocused)
        type("M")
        assertEquals("M$app", textOf("app.ts"))
    }

    @Test
    fun theStatusBarShowsTheCaretOfTheGroupTheUserMovedTo() {
        boot()
        state.splitEditor() // README.md in both groups
        compose.waitForIdle()
        val readme = state.activeModel!!
        editorOf(0).select(readme.offsetAt(2, 0), readme.offsetAt(2, 0))
        editorOf(1).select(readme.offsetAt(3, 4), readme.offsetAt(3, 4))
        compose.waitForIdle()
        compose.onNodeWithText("Ln 4, Col 5").assertExists()
        execute(CommandIds.FOCUS_FIRST_GROUP)
        compose.onNodeWithText("Ln 3, Col 1").assertExists()
        execute(CommandIds.FOCUS_SECOND_GROUP)
        compose.onNodeWithText("Ln 4, Col 5").assertExists()
    }

    @Test
    fun theSettingsPagesJsonButtonOpensTheJsonInItsOwnGroup() {
        boot()
        state.splitEditor() // group 1 active
        state.focusGroup(0)
        state.openSettings() // the Settings page is in group 0
        state.focusGroup(1)
        compose.waitForIdle()
        assertEquals(1, state.activeGroupIndex)
        compose.onNodeWithContentDescription("Open Settings (JSON)").performClick()
        compose.waitForIdle()
        assertEquals("the group of the clicked button is focused", 0, state.activeGroupIndex)
        assertTrue(state.groups[0].tabs.any { it.kind == TabKind.SettingsJson })
        assertFalse(state.groups[1].tabs.any { it.kind == TabKind.SettingsJson })
    }
}
