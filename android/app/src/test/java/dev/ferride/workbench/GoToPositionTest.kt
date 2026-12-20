package dev.ferride.workbench

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Sel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GoToPositionTest {
    private fun open(): WorkbenchState {
        val backend = FakeWorkspaceBackend(mapOf("a.kt" to "first\nx🚀yz\nend"))
        val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        state.start("a.kt")
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = CodeEditorView(host)
        view.setModel(state.activeModel!!)
        host.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        state.editor = view
        return state
    }

    @Test fun columnsMatchServerResultsAndGoBackRestoresTheSelection() {
        val state = open()
        state.editor!!.select(1, 4)
        state.onKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_G, 0, KeyEvent.META_CTRL_ON))
        assertEquals(PaletteMode.GotoLine, state.paletteMode())
        state.paletteQuery += "2:4"
        val item = state.paletteItems(emptyList()).single()
        assertEquals("Go to line 2, column 4", item.label)
        item.run()
        assertFalse(state.paletteOpen)
        assertEquals(Sel.caret(9), state.activeModel!!.selection)
        assertTrue(state.navigation.canGoBack)
        state.navigation.back()
        assertEquals(Sel(1, 4), state.activeModel!!.selection)
    }

    @Test fun plainLineStillWorksAndAColumnNeverSplitsAnEmoji() {
        val state = open()
        fun run(text: String) {
            state.openPalette(PaletteMode.GotoLine)
            state.paletteQuery += text
            state.paletteItems(emptyList()).single().run()
        }
        run("3")
        assertEquals(Sel.caret(12), state.activeModel!!.selection)
        run("2:3")
        assertEquals(Sel.caret(7), state.activeModel!!.selection)
        for (invalid in listOf("0", "4", "2:0", "2:7", "2:", "2:3:4", "2:2147483648")) {
            run(invalid)
            assertTrue(invalid, state.paletteOpen)
            assertEquals(Sel.caret(7), state.activeModel!!.selection)
        }
    }
}
