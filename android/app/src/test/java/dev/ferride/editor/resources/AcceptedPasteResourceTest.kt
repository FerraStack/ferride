package dev.ferride.editor.resources

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * The largest paste a stop shown 4,095 times accepts: 256 characters, 1,048,320 in all (257 would pass
 * the 1,048,576 limit). Every one of the 4,094 mirrors is written, and each write walks all 4,096 ranges.
 * The keystroke through the view over the app's own document is timed on the editor thread.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcceptedPasteResourceTest {
    private val paste = "y".repeat(256)

    @Test
    fun everyCopyOfTheLargestAcceptedPasteIsWritten() {
        val times = mutableListOf<Double>()
        val growth = peakResidentGrowthKiB {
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
        report(
            "accepted-paste",
            "$PLACES places, 256-character paste, 4,094 mirrors written (${PLACES * paste.length} characters on one " +
                "line), 4,095 x 4,096 = 16,773,120 range visits by the loop counts; no warm-up, $REPETITIONS measured, " +
                "each in a new editor; keystroke on the editor thread (no frame drawn): ${summary(times)}; " +
                "peak resident growth over all runs $growth KiB (bound $BOUND_KIB)",
        )
        assertTrue("resident memory grew by $growth KiB, the bound is $BOUND_KIB", growth <= BOUND_KIB)
    }

    private companion object {
        /** Each run takes about a minute on a CI runner: two, and no warm-up. */
        const val REPETITIONS = 2
        const val BOUND_KIB = 512L * 1024
    }
}
