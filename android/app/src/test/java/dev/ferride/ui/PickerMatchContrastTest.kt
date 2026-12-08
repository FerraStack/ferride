package dev.ferride.ui

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.editor.Contrast
import dev.ferride.theme.DarkModern
import dev.ferride.theme.LightModern
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SnippetStore
import dev.ferride.workbench.WorkbenchState
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The letters a filter matched in the Insert Snippet list, as drawn: the pixels of a filtered row are read
 * back from the rendered frame, and the bold matched letters (in the row's checked ink, not a separate
 * highlight color) read on the row's fill at 4.5:1 (the dark theme's selected row was 3.56:1 with the focus
 * blue), in both themes.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PickerMatchContrastTest {
    @get:Rule
    val compose = createComposeRule()

    private fun filtered(dark: Boolean, query: String) {
        val assets = ApplicationProvider.getApplicationContext<Context>().assets
        val store = SnippetStore(
            builtIn = { lang -> runCatching { assets.open("snippets/$lang.json").bufferedReader().use { it.readText() } }.getOrNull() },
            user = { null },
        )
        val file = "src/lib.rs"
        val state = WorkbenchState(
            FakeWorkspaceBackend(initialFiles = mapOf(file to "fn main() {}\n")),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(),
        )
        state.snippetLoader = store::forLanguage
        state.systemDark = dark
        state.start(file)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        compose.runOnIdle {
            state.commands.get(CommandIds.INSERT_SNIPPET)!!.run()
            state.paletteQuery = query
        }
        compose.waitForIdle()
    }

    /** The ink the matched letters of row [index] are drawn in, and the fill they sit on, from the rendered pixels. */
    private fun check(dark: Boolean, index: Int) {
        val c = if (dark) DarkModern else LightModern
        val selected = index == 0
        filtered(dark, "f")
        val rows = compose.onAllNodesWithTag("palette-row")
        val count = rows.fetchSemanticsNodes().size
        assertTrue("the filter leaves several rows: $count", count > index)
        val image = rows[index].captureToImage().toPixelMap()
        val ink = RowColors.pickerLabel(selected, c).toArgb()
        // The row's own fill, read from a pixel of its left padding (before any text).
        val fill = image[6, image.height / 2].toArgb()
        var inked = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                if (near(image[x, y].toArgb(), ink, 2)) inked++
            }
        }
        assertTrue("the matched letters are drawn in ${Integer.toHexString(ink)}: $inked pixels", inked > 20)
        assertTrue(
            "the matched letters ${Integer.toHexString(ink)} on ${Integer.toHexString(fill)}: ${Contrast.ratio(ink, fill)}",
            Contrast.ratio(ink, fill) >= Contrast.MIN_TEXT,
        )
    }

    private fun near(a: Int, b: Int, tolerance: Int): Boolean =
        abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)) <= tolerance &&
            abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)) <= tolerance &&
            abs((a and 0xFF) - (b and 0xFF)) <= tolerance

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun darkSelectedRowsMatchedLettersRead() = check(dark = true, index = 0)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun darkPlainRowsMatchedLettersRead() = check(dark = true, index = 1)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun lightSelectedRowsMatchedLettersRead() = check(dark = false, index = 0)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun lightPlainRowsMatchedLettersRead() = check(dark = false, index = 1)
}
