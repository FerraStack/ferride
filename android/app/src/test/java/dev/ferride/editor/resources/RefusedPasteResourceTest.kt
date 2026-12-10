package dev.ferride.editor.resources

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * A 128 KiB paste into a stop shown 4,095 times: about 512 MiB of copies, which must not be written. The refusal is
 * decided before any copy is measured, so it has a deadline (generous: seconds, not the copies' minutes).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RefusedPasteResourceTest {
    private val paste = ("x".repeat(63) + "\n").repeat(2048)

    @Test
    fun theCopiesAreRefusedWithoutHoldingThem() {
        val times = mutableListOf<Double>()
        val peak = peakMemory {
            repeat(REPETITIONS) {
                MirroredEditor().use { editor ->
                    times += editorThreadMillis { editor.keyboard.commitText(paste, 1) }
                    assertEquals("only the user's text is there", paste.length + 1, editor.model.length)
                    assertEquals(paste + "\n", editor.model.text())
                    assertFalse("the walk is over", editor.view.snippetActive)
                    assertEquals(1, editor.ended.size)
                    assertTrue(editor.ended.single(), "1,048,576" in editor.ended.single())
                }
            }
        }
        val slowest = times.max()
        report(
            "refused-paste",
            "$PLACES places, 128 KiB paste, $REPETITIONS repetitions in new editors, no warm-up; keystroke on the " +
                "editor thread: ${summary(times)}; deadline $DEADLINE_MS ms per refusal; resident growth " +
                "${peak.residentKiB} KiB (bound $BOUND_KIB); heap peak ${peak.heapPeakMiB} MiB (sum of heap pool peaks, " +
                "an upper bound)",
        )
        assertTrue("a refused paste took $slowest ms, the deadline is $DEADLINE_MS ms", slowest <= DEADLINE_MS)
        assertTrue("resident memory grew by ${peak.residentKiB} KiB, the bound is $BOUND_KIB", peak.residentKiB <= BOUND_KIB)
    }

    private companion object {
        const val REPETITIONS = 5

        /** Half of what the copies alone would take (4,094 x 128 KiB). */
        const val BOUND_KIB = 256L * 1024
        const val DEADLINE_MS = 5000.0
    }
}
