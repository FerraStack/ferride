package dev.ferride.editor.resources

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * One more character typed into a stop shown 4,095 times that already holds a word: every keystroke
 * rewrites all 4,094 mirrors, each write walking all 4,096 ranges.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcceptedKeystrokeResourceTest {
    @Test
    fun everyKeystrokeReachesEveryCopy() {
        val times = mutableListOf<Double>()
        var field = "y".repeat(20)
        var growth = 0L
        MirroredEditor().use { editor ->
            editor.keyboard.commitText(field, 1)
            growth = peakResidentGrowthKiB {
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
        report(
            "accepted-keystroke",
            "$PLACES places, one character into a stop of 20 to ${field.length - 1} characters (about " +
                "${PLACES * 20 / 1000}k to ${PLACES * field.length / 1000}k characters on one line), 16,773,120 range " +
                "visits per keystroke by the loop counts; $WARMUPS warm-ups, $REPETITIONS measured, one editor; " +
                "keystroke on the editor thread (no frame drawn): ${summary(times)}; " +
                "peak resident growth over all runs $growth KiB (bound $BOUND_KIB)",
        )
        assertTrue("resident memory grew by $growth KiB, the bound is $BOUND_KIB", growth <= BOUND_KIB)
    }

    private companion object {
        /** Each keystroke takes seconds on a CI runner. */
        const val WARMUPS = 1
        const val REPETITIONS = 3
        const val BOUND_KIB = 256L * 1024
    }
}
