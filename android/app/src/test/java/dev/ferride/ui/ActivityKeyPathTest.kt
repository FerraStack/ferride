package dev.ferride.ui

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Sel
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.PaletteMode
import dev.ferride.workbench.SideView
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The activity under test routes keys exactly like `MainActivity` (the same [routeKeyEvent]). */
class KeyRoutingActivity : ComponentActivity() {
    lateinit var state: WorkbenchState

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = routeKeyEvent(state, event) { super.dispatchKeyEvent(event) }
}

/**
 * The Explorer context menu opened by a real long press while the native editor holds focus: every key goes through the
 * activity's own `dispatchKeyEvent` (the hardware path) and every call a software keyboard makes goes through the
 * editor's real input connection (the IME path). None of it reaches the file behind the menu.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class ActivityKeyPathTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private fun down(code: Int, meta: Int = 0) = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta)

    @Test
    fun ctrlPAfterEscapingALanguagePickerKeepsTheQueryOutOfTheFile() {
        val state = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        state.start("web/app.ts")
        val activity = Robolectric.buildActivity(KeyRoutingActivity::class.java).also { it.get().state = state }.setup().get()
        activity.setContent { FerrideWorkbench(state, imeVisible = true, hardwareKeyboard = true) }
        compose.waitForIdle()
        val original = state.activeModel!!.text()
        compose.runOnUiThread { state.showQuickPick(state.languagePick()) }
        compose.waitForIdle()
        compose.runOnUiThread {
            assertTrue(state.paletteOpen)
            assertTrue(activity.dispatchKeyEvent(down(KeyEvent.KEYCODE_ESCAPE)))
            assertFalse(state.paletteOpen)
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            assertTrue(activity.dispatchKeyEvent(down(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON)))
            assertTrue(state.paletteOpen)
            assertEquals(PaletteMode.Files, state.paletteMode())
        }
        compose.waitForIdle()
        compose.onNode(hasContentDescription(PaletteMode.Files.placeholder)).performTextInput("main")
        compose.waitForIdle()
        assertEquals("main", state.paletteQuery)
        assertEquals(original, state.activeModel!!.text())
    }

    @Test
    fun longPressMenuOverAFocusedNativeEditorKeepsHardwareAndKeyboardInputOutOfTheFile() {
        val state = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        state.start("src/main.rs")
        state.showView(SideView.Explorer)
        val activity = Robolectric.buildActivity(KeyRoutingActivity::class.java).also { it.get().state = state }.setup().get()
        activity.setContent { FerrideWorkbench(state, imeVisible = true, hardwareKeyboard = true) }
        compose.waitForIdle()

        val view = state.editor as CodeEditorView
        compose.runOnUiThread { view.requestFocus() }
        compose.waitForIdle()
        val model = state.activeModel!!
        val ic = compose.runOnUiThread { view.onCreateInputConnection(EditorInfo()) }
        compose.runOnUiThread { assertTrue("the editor holds native focus", view.hasFocus()); model.selection = Sel.caret(0) }
        val text = model.text()
        // Before the menu the keyboard path is live.
        compose.runOnUiThread {
            assertTrue(ic.commitText("Q", 1))
            assertEquals("Q$text", model.text())
            assertTrue(ic.deleteSurroundingText(1, 0))
            assertEquals(text, model.text())
        }

        compose.onNode(hasText("src") and hasRole(Role.Button)).performTouchInput { longClick() }
        compose.waitForIdle()
        compose.runOnUiThread {
            assertNotNull("the long press opens the menu", state.contextMenu)
            assertTrue("native focus stays on the editor", view.hasFocus())
            assertTrue(view.inputInert)
        }
        compose.onNodeWithTag("context-menu").assertExists()

        compose.runOnUiThread {
            // Hardware path: the activity takes every key, the file does not change.
            for (code in listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_SPACE)) {
                assertTrue("key $code is consumed by the menu", activity.dispatchKeyEvent(down(code)))
            }
            assertTrue(activity.dispatchKeyEvent(down(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)))
            assertEquals(text, model.text())
            assertEquals(Sel.caret(0), model.selection)
            assertNotNull("a modified Enter did not activate a row or close the menu", state.contextMenu)
            // IME path: nothing the keyboard sends reaches the file either.
            assertFalse(ic.commitText("Z", 1))
            assertFalse(ic.setComposingText("Zq", 1))
            assertFalse(ic.deleteSurroundingText(0, 3))
            assertTrue(ic.sendKeyEvent(down(KeyEvent.KEYCODE_B)))
            assertEquals(text, model.text())
            assertEquals(Sel.caret(0), model.selection)
        }

        // Escape closes the menu through the same path; the keyboard connection is live again.
        compose.runOnUiThread { assertTrue(activity.dispatchKeyEvent(down(KeyEvent.KEYCODE_ESCAPE))) }
        compose.waitForIdle()
        compose.runOnUiThread {
            assertNull(state.contextMenu)
            assertFalse(view.inputInert)
            assertTrue(ic.commitText("Z", 1))
            assertEquals("Z$text", model.text())
        }
    }
}
