package dev.ferride.editor.resources

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * The control for [AcceptedPasteResourceTest]: the same 1,048,320 characters pasted into a plain document, with no
 * snippet, so the editor's own cost of inserting that much text shows apart from the copies' walk.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlainPasteControlResourceTest {
    private val paste = "y".repeat(256 * PLACES)

    @Test
    fun aPasteOfTheSameSizeIntoAPlainDocument() {
        val times = mutableListOf<Double>()
        val peak = peakMemory {
            repeat(REPETITIONS) {
                PlainEditor("\n").use { editor ->
                    times += editorThreadMillis { editor.keyboard.commitText(paste, 1) }
                    assertEquals(paste.length + 1, editor.model.length)
                }
            }
        }
        report(
            "plain-paste",
            "control for accepted-paste: ${paste.length} characters into a plain document, no snippet; no warm-up, " +
                "$REPETITIONS measured, each in a new editor; keystroke on the editor thread (no frame drawn): " +
                "${summary(times)}; resident growth ${peak.residentKiB} KiB; heap peak ${peak.heapPeakMiB} MiB (sum of " +
                "heap pool peaks, an upper bound)",
        )
    }

    private companion object {
        const val REPETITIONS = 2
    }
}
