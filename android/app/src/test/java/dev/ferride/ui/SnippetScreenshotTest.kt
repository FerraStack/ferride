package dev.ferride.ui

import android.content.Context
import android.view.KeyEvent
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Sel
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SnippetStore
import dev.ferride.workbench.WorkbenchState
import dev.ferride.workbench.userSnippetWriter
import java.io.File
import java.nio.file.Files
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
        importable: Boolean = false,
        setup: (WorkbenchState) -> Unit,
    ) {
        val assets = ApplicationProvider.getApplicationContext<Context>().assets
        // An importable store keeps the user's files as the app does (a folder of `<language>.json` + `.bak`).
        val dir = if (importable) Files.createTempDirectory("snippets").toFile() else null
        val store = SnippetStore(
            builtIn = { lang -> runCatching { assets.open("snippets/$lang.json").bufferedReader().use { it.readText() } }.getOrNull() },
            user = { lang -> dir?.let { File(it, "$lang.json").takeIf { f -> f.isFile }?.readText() } },
            writeUser = if (dir != null) userSnippetWriter(dir) else { _, _ -> error("no user snippets here") },
        )
        val state = WorkbenchState(
            FakeWorkspaceBackend(initialFiles = mapOf(file to text)),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(),
        )
        state.snippetLoader = store::forLanguage
        if (importable) state.snippetInstaller = store::install
        state.systemDark = dark
        state.start(file)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        compose.runOnIdle { setup(state) }
        compose.waitForIdle()
        // A message (the import's result) is on screen in the frame, not already timed out: all of it, and
        // under the editor rather than over its rows.
        state.message?.let {
            val shown = compose.onNodeWithText(it).fetchSemanticsNode()
            assertEquals("the whole message is visible", shown.size.height.toFloat(), shown.boundsInWindow.height, 0.5f)
            compose.runOnIdle {
                val view = state.editor as CodeEditorView
                val at = IntArray(2).also(view::getLocationInWindow)
                assertTrue("$name: the message covers the editor", at[1] + view.height <= shown.boundsInWindow.top)
            }
        }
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

    // ----- Snippets: Import Snippets File… (the file the system picker hands back) ----------------

    private val importFile =
        """{ "Smoke import": { "prefix": "zzimport", "body": ["println!(\"imported ${'$'}{1:name}\");", "${'$'}0"], "description": "Imported by the smoke test" } }"""
    private val notSnippets = """{ "editor.tabSize": 4 }"""

    /** A snippets file was imported: the message says how many, and the file is installed. */
    private fun importSucceeded(s: WorkbenchState) {
        s.importSnippets("rust.json", importFile)
        assertEquals("Imported 1 snippet for Rust", s.message)
    }

    /** A file that is not made of snippets was refused over a working import: the message says why. */
    private fun importRefused(s: WorkbenchState) {
        s.importSnippets("rust.json", importFile)
        s.importSnippets("rust.json", notSnippets)
        val message = s.message!!
        assertTrue(message, message.startsWith("Couldn't import rust.json: "))
        // The snippet that was installed is still there.
        assertTrue(s.snippetsFor(s.activeTab).any { it.prefixes.contains("zzimport") })
    }

    /** After the import its prefix completes like a built-in one. */
    private fun importUsable(s: WorkbenchState) {
        s.importSnippets("rust.json", importFile)
        s.message = null // the completion is the subject of this frame, not the toast
        typeAtEnd(s, "zzi")
        val rows = s.lsp.completionPopup!!.filteredItems
        assertEquals(listOf("zzimport"), rows.map { it.label })
        assertEquals("Snippet: Imported by the smoke test", rows.single().detail)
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

    // The import: success, refusal and the imported prefix in use, at the three widths in both themes.

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneImportOkDark() = shoot("phone_snippet_import_ok", dark = true, importable = true, setup = ::importSucceeded)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneImportOkLight() = shoot("phone_snippet_import_ok", dark = false, importable = true, setup = ::importSucceeded)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneImportRefusedDark() = shoot("phone_snippet_import_refused", dark = true, importable = true, setup = ::importRefused)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneImportRefusedLight() = shoot("phone_snippet_import_refused", dark = false, importable = true, setup = ::importRefused)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneImportUsableDark() = shoot("phone_snippet_import_usable", dark = true, importable = true, setup = ::importUsable)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneImportUsableLight() = shoot("phone_snippet_import_usable", dark = false, importable = true, setup = ::importUsable)

    @Test @Config(qualifiers = MIDDLE)
    fun middleImportOkDark() = shoot("middle_snippet_import_ok", dark = true, importable = true, setup = ::importSucceeded)

    @Test @Config(qualifiers = MIDDLE)
    fun middleImportOkLight() = shoot("middle_snippet_import_ok", dark = false, importable = true, setup = ::importSucceeded)

    @Test @Config(qualifiers = MIDDLE)
    fun middleImportRefusedDark() = shoot("middle_snippet_import_refused", dark = true, importable = true, setup = ::importRefused)

    @Test @Config(qualifiers = MIDDLE)
    fun middleImportRefusedLight() = shoot("middle_snippet_import_refused", dark = false, importable = true, setup = ::importRefused)

    @Test @Config(qualifiers = MIDDLE)
    fun middleImportUsableDark() = shoot("middle_snippet_import_usable", dark = true, importable = true, setup = ::importUsable)

    @Test @Config(qualifiers = MIDDLE)
    fun middleImportUsableLight() = shoot("middle_snippet_import_usable", dark = false, importable = true, setup = ::importUsable)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletImportOkDark() = shoot("tablet_snippet_import_ok", dark = true, importable = true, setup = ::importSucceeded)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletImportOkLight() = shoot("tablet_snippet_import_ok", dark = false, importable = true, setup = ::importSucceeded)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletImportRefusedDark() = shoot("tablet_snippet_import_refused", dark = true, importable = true, setup = ::importRefused)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletImportRefusedLight() = shoot("tablet_snippet_import_refused", dark = false, importable = true, setup = ::importRefused)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletImportUsableDark() = shoot("tablet_snippet_import_usable", dark = true, importable = true, setup = ::importUsable)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletImportUsableLight() = shoot("tablet_snippet_import_usable", dark = false, importable = true, setup = ::importUsable)
}
