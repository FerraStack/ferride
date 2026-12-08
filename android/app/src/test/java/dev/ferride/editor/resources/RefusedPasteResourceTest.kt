package dev.ferride.editor.resources

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/** A 128 KiB paste into a stop shown 4,095 times: about 512 MiB of copies, which must not be written. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RefusedPasteResourceTest {
    private val paste = ("x".repeat(63) + "\n").repeat(2048)

    @Test
    fun theCopiesAreRefusedWithoutHoldingThem() {
        val times = mutableListOf<Double>()
        val growth = peakResidentGrowthKiB {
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
        report(
            "refused-paste",
            "$PLACES places, 128 KiB paste, $REPETITIONS repetitions in new editors, no warm-up; keystroke on the " +
                "editor thread: ${summary(times)}; peak resident growth $growth KiB (bound $BOUND_KIB)",
        )
        assertTrue("resident memory grew by $growth KiB, the bound is $BOUND_KIB", growth <= BOUND_KIB)
    }

    private companion object {
        const val REPETITIONS = 5

        /** Half of what the copies alone would take (4,094 x 128 KiB). */
        const val BOUND_KIB = 256L * 1024
    }
}
