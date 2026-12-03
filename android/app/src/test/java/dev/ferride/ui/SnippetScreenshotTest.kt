package dev.ferride.ui

import android.content.Context
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.ferride.editor.Sel
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SnippetStore
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Between the phone and the tablet: 700dp wide (1400x2000 px). */
private const val MIDDLE = "w700dp-h1000dp-xhdpi"

/**
 * Snippets in the UI, with the built-in Rust snippets from the app's assets: the completion popup that
 * opens while typing a prefix (the server's items would sit in the same list), the snippet inserted with
 * its first placeholder selected, a choice stop and the Insert Snippet quick pick. Phone (1080x2400), an
 * intermediate width (700dp) and tablet (2560x1600), dark and light.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SnippetScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val code = "/// Greets someone.\nfn greet(name: &str) {\n    println!(\"hello, {name}\");\n}\n\n"

    private fun shoot(
        name: String,
        dark: Boolean,
        file: String = "src/lib.rs",
        text: String = code,
        setup: (WorkbenchState) -> Unit,
    ) {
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
        state.systemDark = dark
        state.start(file)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        compose.runOnIdle { setup(state) }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png")
    }

    /** Types a character at the end of the file, like the keyboard: the snippet popup opens. */
    private fun typeAtEnd(s: WorkbenchState, text: String) {
        val tab = s.activeTab!!
        val m = tab.model!!
        for (ch in text) {
            m.selection = Sel.caret(m.length)
            m.insert(ch.toString(), true)
            s.onEditorChanged(tab, true)
        }
    }

    private fun popupWithSecondRowSelected(s: WorkbenchState) {
        typeAtEnd(s, "f")
        val rows = s.lsp.completionPopup!!.filteredItems
        assertEquals(listOf("fn", "for", "iflet", "pfn"), rows.map { it.label })
        assertEquals("Snippet: Function", rows[0].detail)
        s.onEditorKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
    }

    private fun inserted(s: WorkbenchState) {
        typeAtEnd(s, "fn")
        s.onEditorKeyDown(KeyEvent.KEYCODE_ENTER, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        val m = s.activeModel!!
        assertEquals("name", m.textRange(m.selection.start, m.selection.end))
    }

    /** The built-in Markdown task list: its first stop offers the options of a choice. */
    private fun choiceStop(s: WorkbenchState) {
        val task = s.snippetsFor(s.activeTab).first { it.prefixes.contains("task") }
        s.activeModel!!.let { it.selection = Sel.caret(it.length) }
        s.insertSnippet(task)
        val rows = s.lsp.completionPopup!!.filteredItems
        assertEquals(listOf("(space)", "x"), rows.map { it.label })
        s.onEditorKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
    }

    private fun insertSnippetPick(s: WorkbenchState) {
        s.commands.get(CommandIds.INSERT_SNIPPET)!!.run()
        assertNotNull(s.quickPick)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneSnippetCompletionDark() = shoot("phone_snippet_completion", dark = true, setup = ::popupWithSecondRowSelected)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneSnippetCompletionLight() = shoot("phone_snippet_completion", dark = false, setup = ::popupWithSecondRowSelected)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneSnippetInsertedDark() = shoot("phone_snippet_inserted", dark = true, setup = ::inserted)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneSnippetInsertedLight() = shoot("phone_snippet_inserted", dark = false, setup = ::inserted)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneInsertSnippetDark() = shoot("phone_insert_snippet", dark = true, setup = ::insertSnippetPick)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneInsertSnippetLight() = shoot("phone_insert_snippet", dark = false, setup = ::insertSnippetPick)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneSnippetChoiceDark() =
        shoot("phone_snippet_choice", dark = true, file = "notes.md", text = "# Todo\n\n", setup = ::choiceStop)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneSnippetChoiceLight() =
        shoot("phone_snippet_choice", dark = false, file = "notes.md", text = "# Todo\n\n", setup = ::choiceStop)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletSnippetCompletionDark() = shoot("tablet_snippet_completion", dark = true, setup = ::popupWithSecondRowSelected)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletSnippetCompletionLight() = shoot("tablet_snippet_completion", dark = false, setup = ::popupWithSecondRowSelected)

    // The tablet and the intermediate width show the same scenes as the phone: the popup rows, the
    // selected placeholder, the choice stop and the picker must read at every width in both themes.

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletSnippetInsertedDark() = shoot("tablet_snippet_inserted", dark = true, setup = ::inserted)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletSnippetInsertedLight() = shoot("tablet_snippet_inserted", dark = false, setup = ::inserted)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletInsertSnippetDark() = shoot("tablet_insert_snippet", dark = true, setup = ::insertSnippetPick)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletInsertSnippetLight() = shoot("tablet_insert_snippet", dark = false, setup = ::insertSnippetPick)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletSnippetChoiceDark() =
        shoot("tablet_snippet_choice", dark = true, file = "notes.md", text = "# Todo\n\n", setup = ::choiceStop)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletSnippetChoiceLight() =
        shoot("tablet_snippet_choice", dark = false, file = "notes.md", text = "# Todo\n\n", setup = ::choiceStop)

    @Test @Config(qualifiers = MIDDLE)
    fun middleSnippetCompletionDark() = shoot("middle_snippet_completion", dark = true, setup = ::popupWithSecondRowSelected)

    @Test @Config(qualifiers = MIDDLE)
    fun middleSnippetCompletionLight() = shoot("middle_snippet_completion", dark = false, setup = ::popupWithSecondRowSelected)

    @Test @Config(qualifiers = MIDDLE)
    fun middleSnippetInsertedDark() = shoot("middle_snippet_inserted", dark = true, setup = ::inserted)

    @Test @Config(qualifiers = MIDDLE)
    fun middleSnippetInsertedLight() = shoot("middle_snippet_inserted", dark = false, setup = ::inserted)

    @Test @Config(qualifiers = MIDDLE)
    fun middleInsertSnippetDark() = shoot("middle_insert_snippet", dark = true, setup = ::insertSnippetPick)

    @Test @Config(qualifiers = MIDDLE)
    fun middleInsertSnippetLight() = shoot("middle_insert_snippet", dark = false, setup = ::insertSnippetPick)

    @Test @Config(qualifiers = MIDDLE)
    fun middleSnippetChoiceDark() =
        shoot("middle_snippet_choice", dark = true, file = "notes.md", text = "# Todo\n\n", setup = ::choiceStop)

    @Test @Config(qualifiers = MIDDLE)
    fun middleSnippetChoiceLight() =
        shoot("middle_snippet_choice", dark = false, file = "notes.md", text = "# Todo\n\n", setup = ::choiceStop)
}
