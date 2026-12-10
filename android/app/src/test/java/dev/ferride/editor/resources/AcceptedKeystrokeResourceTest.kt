package dev.ferride.editor.resources

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * One more character typed into a stop shown 4,095 times that already holds a word: every keystroke rewrites all
 * 4,094 mirrors, in one model call. Budget: a median of 2 s per keystroke on the hosted runner (the target).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcceptedKeystrokeResourceTest {
    @Test
    fun everyKeystrokeReachesEveryCopy() {
        val times = mutableListOf<Double>()
        var field = "y".repeat(20)
        var peak = PeakMemory(0, 0)
        MirroredEditor().use { editor ->
            editor.keyboard.commitText(field, 1)
            peak = peakMemory {
                repeat(WARMUPS + REPETITIONS) { run ->
                    val took = editorThreadMillis { editor.keyboard.commitText("z", 1) }
                    field += "z"
                    if (run >= WARMUPS) times += took
                    assertEquals(PLACES * field.length + 1, editor.model.length)
                }
            }
            assertEquals(field.repeat(PLACES) + "\n", editor.model.text())
            assertTrue(editor.view.snippetActive)
            assertTrue(editor.ended.isEmpty())
        }
        val median = medianMs(times)
        report(
            "accepted-keystroke",
            "$PLACES places, one character into a stop of 20 to ${field.length - 1} characters (about " +
                "${PLACES * 20 / 1000}k to ${PLACES * field.length / 1000}k characters on one line), 4,095 x 4,096 = " +
                "16,773,120 range visits per keystroke by the old walk; $WARMUPS warm-up, $REPETITIONS measured, one " +
                "editor; keystroke on the editor thread (no frame drawn): ${summary(times)}; budget median " +
                "$KEYSTROKE_BUDGET_MS ms; resident growth ${peak.residentKiB} KiB (bound $BOUND_KIB); heap peak " +
                "${peak.heapPeakMiB} MiB (sum of heap pool peaks, an upper bound)",
        )
        assertTrue("median keystroke $median ms, the budget is $KEYSTROKE_BUDGET_MS ms", median <= KEYSTROKE_BUDGET_MS)
        assertTrue("resident memory grew by ${peak.residentKiB} KiB, the bound is $BOUND_KIB", peak.residentKiB <= BOUND_KIB)
    }

    private companion object {
        const val WARMUPS = 1
        const val REPETITIONS = 3
        const val BOUND_KIB = 256L * 1024
        const val KEYSTROKE_BUDGET_MS = 2000.0
    }
}
