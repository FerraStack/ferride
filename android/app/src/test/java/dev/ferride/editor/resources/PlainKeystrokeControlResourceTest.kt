package dev.ferride.editor.resources

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.editor.Sel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * The control for [AcceptedKeystrokeResourceTest]: a keystroke into a plain document of the same size (the
 * most-mirrored snippet's document before its keystroke, with no snippet in it), so the editor's own cost of a
 * keystroke at that size shows apart from the copies' walk.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlainKeystrokeControlResourceTest {
    @Test
    fun aKeystrokeInAPlainDocumentOfTheSameSize() {
        val times = mutableListOf<Double>()
        val start = "y".repeat(20).repeat(PLACES) + "\n"
        var peak = PeakMemory(0, 0)
        PlainEditor(start).use { editor ->
            editor.model.selection = Sel(20, 20)
            peak = peakMemory {
                repeat(WARMUPS + REPETITIONS) { run ->
                    val took = editorThreadMillis { editor.keyboard.commitText("z", 1) }
                    if (run >= WARMUPS) times += took
                }
            }
            assertEquals(start.length + WARMUPS + REPETITIONS, editor.model.length)
        }
        report(
            "plain-keystroke",
            "control for accepted-keystroke: a plain document of ${start.length} characters, one character typed after " +
                "its first 20; $WARMUPS warm-up, $REPETITIONS measured, one editor; keystroke on the editor thread (no " +
                "frame drawn): ${summary(times)}; resident growth ${peak.residentKiB} KiB; heap peak " +
                "${peak.heapPeakMiB} MiB (sum of heap pool peaks, an upper bound)",
        )
    }

    private companion object {
        const val WARMUPS = 1
        const val REPETITIONS = 3
    }
}
