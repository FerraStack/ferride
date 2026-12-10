package dev.ferride.editor.resources

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * The largest paste a stop shown 4,095 times accepts: 256 characters, 1,048,320 in all (257 would pass the 1,048,576
 * limit). Every one of the 4,094 mirrors is written, in one model call. Budget: a median of 5 s on the hosted runner.
 * The keystroke through the view over the app's own document is timed on the editor thread.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcceptedPasteResourceTest {
    private val paste = "y".repeat(256)

    @Test
    fun everyCopyOfTheLargestAcceptedPasteIsWritten() {
        val times = mutableListOf<Double>()
        val peak = peakMemory {
            repeat(REPETITIONS) {
                MirroredEditor().use { editor ->
                    times += editorThreadMillis { editor.keyboard.commitText(paste, 1) }
                    assertEquals(PLACES * paste.length + 1, editor.model.length)
                    assertEquals(paste.repeat(PLACES) + "\n", editor.model.text())
                    assertTrue("the walk goes on", editor.view.snippetActive)
                    assertTrue(editor.ended.isEmpty())
                }
            }
        }
        val median = medianMs(times)
        report(
            "accepted-paste",
            "$PLACES places, 256-character paste, 4,094 mirrors written in one model call (${PLACES * paste.length} " +
                "characters on one line); no warm-up, $REPETITIONS measured, each in a new editor; keystroke on the " +
                "editor thread (no frame drawn): ${summary(times)}; budget median $PASTE_BUDGET_MS ms; resident growth " +
                "${peak.residentKiB} KiB (bound $BOUND_KIB); heap peak ${peak.heapPeakMiB} MiB (sum of heap pool peaks, " +
                "an upper bound)",
        )
        assertTrue("median paste $median ms, the budget is $PASTE_BUDGET_MS ms", median <= PASTE_BUDGET_MS)
        assertTrue("resident memory grew by ${peak.residentKiB} KiB, the bound is $BOUND_KIB", peak.residentKiB <= BOUND_KIB)
    }

    private companion object {
        /** Each run takes about a minute on a CI runner: two, and no warm-up. */
        const val REPETITIONS = 2
        const val BOUND_KIB = 512L * 1024
        const val PASTE_BUDGET_MS = 5000.0
    }
}
