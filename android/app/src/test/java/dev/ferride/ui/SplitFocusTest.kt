package dev.ferride.ui

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowWindowManagerGlobal

/**
 * Two editor groups in the real workbench: the keyboard, the document's selection and the commands
 * follow the group the user moved to (Ctrl+1 / Ctrl+2, a tab tap, the Settings page's JSON button).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
class SplitFocusTest {
    // No activity up front: a window takes the touch mode in force when it is created, so [boot] creates it.
    @get:Rule
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<ComponentActivity>? = null

    private val backend = FakeWorkspaceBackend()
    private val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
    private val root get() = backend.root

    private var touchModeBefore: Boolean? = null

    /** Touch mode is process-wide: remembered here and put back after the test. */
    private fun setTouchMode(on: Boolean) {
        if (touchModeBefore == null) touchModeBefore = ShadowWindowManagerGlobal.getInTouchMode()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(on)
    }

    @After
    fun closeTheWindowAndRestoreTouchMode() {
        try {
            scenario?.close()
        } finally {
            touchModeBefore?.let { InstrumentationRegistry.getInstrumentation().setInTouchMode(it) }
        }
    }

    private fun boot() {
        scenario = ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity ->
            activity.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        }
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
    fun theKeyboardStaysPutWhenNoEditorHadIt() = noEditorHadTheKeyboard(touchMode = false)

    @Test
    fun theKeyboardStaysPutWhenNoEditorHadItInTouchMode() = noEditorHadTheKeyboard(touchMode = true)

    private fun noEditorHadTheKeyboard(touchMode: Boolean) {
        setTouchMode(touchMode)
        boot()
        assertEquals("the mode under test is in effect", touchMode, editorOf(0).isInTouchMode)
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
        setTouchMode(touchMode)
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

    // ----- two mounted editors ---------------------------------------------------------------

    private fun tabIn(group: Int, name: String) = state.groups[group].tabs.indexOfFirst { it.name == name }

    private fun pageIn(group: Int, kind: TabKind) = state.groups[group].tabs.indexOfFirst { it.kind == kind }

    /** The text of every open document. */
    private fun files() = state.allTabs.filter { it.model != null }.associate { it.name to it.model!!.text() }

    private fun select(group: Int, index: Int) {
        state.selectTab(index, state.groups[group])
        compose.waitForIdle()
    }

    /**
     * Both groups have a mounted editor: the first shows main.rs, the second (tabs main.rs, app.ts,
     * README.md) shows README.md and has the keyboard.
     */
    private fun twoEditors(touchMode: Boolean) {
        setTouchMode(touchMode)
        boot()
        select(0, tabIn(0, "main.rs"))
        state.splitEditor()
        state.openFile("$root/web/app.ts", preview = false)
        state.openFile("$root/README.md", preview = false)
        compose.waitForIdle()
        editorOf(1).requestFocus()
        compose.waitForIdle()
        assertEquals("the mode under test is in effect", touchMode, editorOf(1).isInTouchMode)
        assertTrue(editorOf(1).isFocused)
        assertFalse("only the focused group's editor is focusable", editorOf(0).isFocusable)
    }

    /** A key typed now reaches the focused file (so that "no file changed" elsewhere means something). */
    private fun assertTypes(editor: CodeEditorView, file: String) {
        val before = files()
        press(editor)
        assertNotEquals("control: the key types into $file", before.getValue(file), textOf(file))
        assertEquals(before - file, files() - file)
    }

    /** [attached] is still in the window: the key goes through it to whatever holds the Android focus. */
    private fun assertNoEditorHasTheKeyboard(page: TabKind, group: Int, attached: CodeEditorView, gone: CodeEditorView) {
        assertEquals("$page: the focused group does not change", group, state.activeGroupIndex)
        assertEquals(page, state.activeTab!!.kind)
        assertTrue(attached.isAttachedToWindow)
        assertFalse("$page: the editor still on screen is not focused", attached.hasFocus())
        assertFalse("$page: the editor that left is not focused", gone.hasFocus())
        assertFalse("$page", state.editorFocused)
        assertFalse("$page", state.editorFocusPending)
        val before = files()
        press(attached)
        assertEquals("$page: typing reaches no file", before, files())
    }

    private fun theFocusedGroupSwitchesToAPage(touchMode: Boolean) {
        twoEditors(touchMode)
        val other = editorOf(0)
        val pages = listOf<Pair<TabKind, () -> Unit>>(
            TabKind.Settings to { state.openSettings() },
            TabKind.Welcome to { state.openWelcome() },
            TabKind.MarkdownPreview to { state.openMarkdownPreview(toSide = false) },
        )
        for ((page, show) in pages) {
            val editor = editorOf(1)
            assertTrue("$page: starts with the keyboard", editor.isFocused)
            assertTypes(editor, "README.md")
            show()
            compose.waitForIdle()
            assertNoEditorHasTheKeyboard(page, group = 1, attached = other, gone = editor)
            // Back to the file in the same group: the keyboard returns by itself.
            select(1, tabIn(1, "README.md"))
            assertTrue("$page: the keyboard comes back with the editor", editorOf(1).isFocused)
        }
        // The same with the pages already open: a tap on their tabs.
        for ((page, _) in pages) {
            val editor = editorOf(1)
            select(1, pageIn(1, page))
            assertNoEditorHasTheKeyboard(page, group = 1, attached = other, gone = editor)
            select(1, tabIn(1, "README.md"))
        }
    }

    @Test
    fun theFocusedGroupSwitchingToAPageKeepsTheKeyboardFromTheOtherEditor() =
        theFocusedGroupSwitchesToAPage(touchMode = false)

    @Test
    fun theFocusedGroupSwitchingToAPageKeepsTheKeyboardFromTheOtherEditorInTouchMode() =
        theFocusedGroupSwitchesToAPage(touchMode = true)

    private fun closingTheEditorTabLeavesAPage(touchMode: Boolean) {
        twoEditors(touchMode)
        state.openSettings() // the second group: main.rs, app.ts, README.md, Settings
        compose.waitForIdle()
        select(1, tabIn(1, "README.md"))
        val editor = editorOf(1)
        assertTrue(editor.isFocused)
        state.requestCloseTab(tabIn(1, "README.md"), state.groups[1])
        compose.waitForIdle()
        assertNoEditorHasTheKeyboard(TabKind.Settings, group = 1, attached = editorOf(0), gone = editor)
    }

    @Test
    fun closingTheFocusedEditorTabBeforeAPageLeavesTheOtherEditorAlone() = closingTheEditorTabLeavesAPage(touchMode = false)

    @Test
    fun closingTheFocusedEditorTabBeforeAPageLeavesTheOtherEditorAloneInTouchMode() =
        closingTheEditorTabLeavesAPage(touchMode = true)

    private fun aPageTabOfTheOtherGroupIsTapped(touchMode: Boolean) {
        twoEditors(touchMode)
        state.focusGroup(0) // the first group: main.rs, README.md, then the pages
        state.openSettings()
        state.openWelcome()
        state.selectTab(tabIn(0, "README.md"))
        state.openMarkdownPreview(toSide = false)
        compose.waitForIdle()
        for (page in listOf(TabKind.Settings, TabKind.Welcome, TabKind.MarkdownPreview)) {
            select(0, tabIn(0, "main.rs"))
            execute(CommandIds.FOCUS_SECOND_GROUP)
            val shownThere = editorOf(0)
            val editor = editorOf(1)
            assertTrue("$page: starts with the keyboard in the second group", editor.isFocused)
            assertTypes(editor, "README.md")
            select(0, pageIn(0, page)) // what the tab's click does
            assertNoEditorHasTheKeyboard(page, group = 0, attached = editor, gone = shownThere)
        }
    }

    @Test
    fun tappingAPageTabOfAGroupShowingAnEditorLeavesBothEditorsWithoutTheKeyboard() =
        aPageTabOfTheOtherGroupIsTapped(touchMode = false)

    @Test
    fun tappingAPageTabOfAGroupShowingAnEditorLeavesBothEditorsWithoutTheKeyboardInTouchMode() =
        aPageTabOfTheOtherGroupIsTapped(touchMode = true)

    private fun tap(editor: CodeEditorView) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, down, action, editor.width / 2f, editor.height / 2f, 0)
            editor.dispatchTouchEvent(event)
            event.recycle()
        }
        compose.waitForIdle()
    }

    private fun assertKeyboardIn(group: Int) {
        assertEquals(focusState(), group, state.activeGroupIndex)
        assertTrue(focusState(), editorOf(group).isFocused)
        assertFalse(focusState(), editorOf(1 - group).hasFocus())
        assertFalse(focusState(), editorOf(1 - group).isFocusable)
        assertTrue(focusState(), state.editorFocused)
    }

    private fun theOtherEditorIsTapped(touchMode: Boolean) {
        twoEditors(touchMode)
        tap(editorOf(0))
        assertKeyboardIn(0)
        assertTypes(editorOf(0), "main.rs")
        tap(editorOf(1))
        assertKeyboardIn(1)
        assertTypes(editorOf(1), "README.md")
    }

    @Test
    fun tappingTheOtherGroupsEditorMovesTheKeyboardThere() = theOtherEditorIsTapped(touchMode = false)

    @Test
    fun tappingTheOtherGroupsEditorMovesTheKeyboardThereInTouchMode() = theOtherEditorIsTapped(touchMode = true)

    private fun aScreenReaderFocusesTheOtherEditor(touchMode: Boolean) {
        twoEditors(touchMode)
        val node = editorOf(0).createAccessibilityNodeInfo()
        assertTrue(node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_FOCUS })
        assertTrue(editorOf(0).performAccessibilityAction(AccessibilityNodeInfo.ACTION_FOCUS, null))
        compose.waitForIdle()
        assertKeyboardIn(0)
    }

    @Test
    fun aScreenReaderCanFocusTheOtherGroupsEditor() = aScreenReaderFocusesTheOtherEditor(touchMode = false)

    @Test
    fun aScreenReaderCanFocusTheOtherGroupsEditorInTouchMode() = aScreenReaderFocusesTheOtherEditor(touchMode = true)

    /** The screen reader reaches an editor only through the tree: not focusable must not mean not there. */
    private fun theOtherEditorIsInTheAccessibilityTree(touchMode: Boolean) {
        twoEditors(touchMode)
        val other = editorOf(0)
        assertFalse(other.takesKeyboard)
        assertTrue(other.isImportantForAccessibility)
        assertTrue(other.createAccessibilityNodeInfo().isImportantForAccessibility)
        val children = ArrayList<View>()
        (other.parent as ViewGroup).addChildrenForAccessibility(children)
        assertTrue("the parent offers it to the screen reader", other in children)
        // Being listed gives it nothing of the keyboard.
        assertFalse(other.isFocusable)
        assertFalse(other.hasFocus())
        assertTrue(editorOf(1).isFocused)
    }

    @Test
    fun theOtherGroupsEditorStaysInTheAccessibilityTree() = theOtherEditorIsInTheAccessibilityTree(touchMode = false)

    @Test
    fun theOtherGroupsEditorStaysInTheAccessibilityTreeInTouchMode() =
        theOtherEditorIsInTheAccessibilityTree(touchMode = true)

    // ----- the parked keyboard and other text inputs -----------------------------------------

    /** The keyboard was parked: the first group went from its editor to Settings while it had it. */
    private fun parkedOnSettings(touchMode: Boolean) {
        twoEditors(touchMode)
        execute(CommandIds.FOCUS_FIRST_GROUP)
        assertTrue(editorOf(0).isFocused)
        state.openSettings()
        compose.waitForIdle()
        assertTrue(state.editorKeyboardParked)
        assertFalse(editorOf(1).hasFocus())
    }

    private fun focusSettingsSearch() {
        compose.onNodeWithContentDescription("Search settings").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Search settings").assertIsFocused()
        assertFalse("a text input has the keyboard: no editor is owed it", state.editorKeyboardParked)
    }

    private fun assertNothingStolen() {
        assertFalse(editorOf(1).hasFocus())
        assertFalse(state.editorFocused)
        assertFalse(state.editorFocusPending)
        val before = files()
        press(editorOf(1))
        assertEquals("typing reaches no file", before, files())
    }

    private fun changingGroupsFromATextInput(touchMode: Boolean) {
        parkedOnSettings(touchMode)
        focusSettingsSearch()
        execute(CommandIds.FOCUS_SECOND_GROUP)
        assertNothingStolen()
    }

    @Test
    fun changingGroupsDoesNotTakeTheKeyboardFromATextInput() = changingGroupsFromATextInput(touchMode = false)

    @Test
    fun changingGroupsDoesNotTakeTheKeyboardFromATextInputInTouchMode() = changingGroupsFromATextInput(touchMode = true)

    private fun closingThePageGroupFromATextInput(touchMode: Boolean) {
        parkedOnSettings(touchMode)
        focusSettingsSearch()
        state.closeActiveGroup()
        compose.waitForIdle()
        assertEquals(1, state.groups.size)
        assertFalse(state.editorFocused)
        assertFalse(state.editorFocusPending)
        assertFalse((state.editor as CodeEditorView).hasFocus())
    }

    @Test
    fun closingThePageGroupDoesNotTakeTheKeyboardFromATextInput() = closingThePageGroupFromATextInput(touchMode = false)

    @Test
    fun closingThePageGroupDoesNotTakeTheKeyboardFromATextInputInTouchMode() =
        closingThePageGroupFromATextInput(touchMode = true)

    @Test
    fun formatFromThePaletteReturnsUndoAndRedoToTheEditor() {
        setTouchMode(true)
        boot()
        val view = editorOf(0)
        val original = state.activeModel!!.text()
        view.requestFocus()
        compose.waitForIdle()
        type("A")
        val edited = state.activeModel!!.text()
        assertNotEquals(original, edited)

        execute(CommandIds.SHOW_COMMANDS)
        assertFalse("the palette owns text input", state.editorFocused)
        // Focus must return even if there is no server. Waiting for a reply to take focus
        // could redirect keystrokes that the user had meanwhile aimed at the terminal.
        state.paletteItems(emptyList()).single { it.detail == CommandIds.FORMAT }.run()
        compose.waitForIdle()
        assertFalse(state.paletteOpen)
        assertTrue("the Android view regained focus after Format Document", view.hasFocus())
        assertTrue("editing keybindings follow the focused view", state.editorFocused)
        fun ctrl(key: Int) = state.dispatchKey(
            KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, key, 0, KeyEvent.META_CTRL_ON),
        )
        assertTrue(ctrl(KeyEvent.KEYCODE_Z))
        assertEquals(original, state.activeModel!!.text())
        assertTrue(ctrl(KeyEvent.KEYCODE_Y))
        assertEquals(edited, state.activeModel!!.text())
    }

    private fun changingGroupsAfterTheCommandPalette(touchMode: Boolean) {
        parkedOnSettings(touchMode)
        execute(CommandIds.SHOW_COMMANDS)
        assertFalse("the palette's input has the keyboard", state.editorKeyboardParked)
        state.paletteOpen = false
        compose.waitForIdle()
        execute(CommandIds.FOCUS_SECOND_GROUP)
        assertNothingStolen()
    }

    @Test
    fun theCommandPaletteEndsTheParkedKeyboard() = changingGroupsAfterTheCommandPalette(touchMode = false)

    @Test
    fun theCommandPaletteEndsTheParkedKeyboardInTouchMode() = changingGroupsAfterTheCommandPalette(touchMode = true)

    private fun leavingAPageWithNoOtherInput(touchMode: Boolean) {
        parkedOnSettings(touchMode)
        execute(CommandIds.FOCUS_SECOND_GROUP)
        assertKeyboardRestored()
        // And by closing the page's group.
        execute(CommandIds.FOCUS_FIRST_GROUP)
        assertTrue(state.editorKeyboardParked)
        state.closeActiveGroup()
        compose.waitForIdle()
        assertEquals(1, state.groups.size)
        assertTrue((state.editor as CodeEditorView).isFocused)
    }

    private fun assertKeyboardRestored() {
        assertTrue(editorOf(1).isFocused)
        assertTrue(state.editorFocused)
        assertFalse(state.editorKeyboardParked)
        assertTypes(editorOf(1), "README.md")
    }

    @Test
    fun theParkedKeyboardReturnsWhenNoInputTookIt() = leavingAPageWithNoOtherInput(touchMode = false)

    @Test
    fun theParkedKeyboardReturnsWhenNoInputTookItInTouchMode() = leavingAPageWithNoOtherInput(touchMode = true)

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

    /** The activity's key path with a hardware keyboard. */
    private fun chord(code: Int, meta: Int) {
        assertTrue(state.dispatchKey(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta)))
        compose.waitForIdle()
    }

    @Test
    fun multiCursorKeysAndTypingStayInTheFocusedGroup() {
        boot()
        state.splitEditor()
        state.openFile("$root/web/app.ts", preview = false) // group 1: app.ts, group 0: README.md
        compose.waitForIdle()
        editorOf(1).requestFocus()
        compose.waitForIdle()
        val readme = textOf("README.md")
        val app = textOf("app.ts")

        chord(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON)
        assertEquals(2, editorOf(1).shownCursors()!!.all.size)
        assertEquals(1, editorOf(0).shownCursors()!!.all.size)
        compose.onNodeWithText("Ln 2, Col 1 (2 selections)").assertExists()
        type("Z")
        val typed = app.split('\n').mapIndexed { i, line -> if (i < 2) "Z$line" else line }.joinToString("\n")
        assertEquals(typed, textOf("app.ts"))
        assertEquals("the other group's file is untouched", readme, textOf("README.md"))

        execute(CommandIds.FOCUS_FIRST_GROUP)
        compose.onNodeWithText("Ln 1, Col 1").assertExists()
        execute(CommandIds.FOCUS_SECOND_GROUP)
        compose.onNodeWithText("Ln 2, Col 2 (2 selections)").assertExists()
    }

    @Test
    fun oneFileInBothGroupsHasCursorsPerEditorAndTheStatusBarFollows() {
        boot()
        state.splitEditor() // README.md in both groups
        compose.waitForIdle()
        val readme = state.activeModel!!
        editorOf(0).select(readme.offsetAt(2, 0), readme.offsetAt(2, 0))
        editorOf(0).insertCursor(above = false)
        editorOf(1).select(readme.offsetAt(3, 4), readme.offsetAt(3, 4))
        compose.waitForIdle()
        compose.onNodeWithText("Ln 4, Col 5").assertExists()
        execute(CommandIds.FOCUS_FIRST_GROUP)
        compose.onNodeWithText("Ln 4, Col 1 (2 selections)").assertExists()
        assertEquals(2, readme.selections.size)
        execute(CommandIds.FOCUS_SECOND_GROUP)
        compose.onNodeWithText("Ln 4, Col 5").assertExists()
        assertEquals(1, readme.selections.size)
        assertEquals("the first group remembers its two", 2, editorOf(0).shownCursors()!!.all.size)
    }

    @Test
    fun altClickInTheOtherGroupsEditorMovesThereAndAddsACursor() {
        boot()
        state.splitEditor()
        state.openFile("$root/web/app.ts", preview = false)
        compose.waitForIdle()
        editorOf(1).requestFocus()
        compose.waitForIdle()
        val view = editorOf(0)
        val point = view.pointOf(view.model!!.offsetAt(2, 0))
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time + action * 10, action, point.x, point.y, KeyEvent.META_ALT_ON)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
        compose.waitForIdle()
        assertEquals(0, state.activeGroupIndex)
        assertTrue(focusState(), view.hasFocus())
        assertFalse(focusState(), editorOf(1).hasFocus())
        assertEquals(2, view.shownCursors()!!.all.size)
        assertEquals(1, editorOf(1).shownCursors()!!.all.size)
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
