package dev.ferride.editor.resources

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.editor.RustEditorModel
import dev.ferride.editor.Sel
import dev.ferride.editor.SnippetSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * The largest paste a stop shown 4,095 times accepts: 256 characters, 1,048,320 in all (257 would pass
 * the 1,048,576 limit). Every one of the 4,094 mirrors is written, and each write walks all 4,096 ranges.
 * Timed twice: the whole keystroke through the view, and the snippet session's part of it alone.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AcceptedPasteResourceTest {
    private val paste = "y".repeat(256)

    @Test
    fun everyCopyOfTheLargestAcceptedPasteIsWritten() {
        val keystroke = mutableListOf<Double>()
        val batch = mutableListOf<Double>()
        val growth = peakResidentGrowthKiB {
            repeat(WARMUPS + REPETITIONS) { run ->
                MirroredEditor().use { editor ->
                    val took = editorThreadMillis { editor.keyboard.commitText(paste, 1) }
                    if (run >= WARMUPS) keystroke += took
                    assertEquals(PLACES * paste.length + 1, editor.model.length)
                    assertEquals(paste.repeat(PLACES) + "\n", editor.model.text())
                    assertTrue("the walk goes on", editor.view.snippetActive)
                    assertTrue(editor.ended.isEmpty())
                }
                val took = sessionAlone()
                if (run >= WARMUPS) batch += took
            }
        }
        report(
            "accepted-paste",
            "$PLACES places, 256-character paste, 4,094 mirrors written (${PLACES * paste.length} characters on one " +
                "line), 4,095 x 4,096 = 16,773,120 range visits by the loop counts; $WARMUPS warm-ups, " +
                "$REPETITIONS measured, each in a new editor; keystroke on the editor thread (no frame drawn): " +
                "${summary(keystroke)}; the session's onEdit alone: ${summary(batch)}; " +
                "peak resident growth over all runs $growth KiB (bound $BOUND_KIB)",
        )
        assertTrue("resident memory grew by $growth KiB, the bound is $BOUND_KIB", growth <= BOUND_KIB)
    }

    /** The same edit given to the session over the same document, with no view around it. */
    private fun sessionAlone(): Double {
        val model = RustEditorModel.create("", "a.rs")
        try {
            val expanded = mostMirrored()
            model.replace(0, 0, expanded.text, false)
            val session = SnippetSession.create(model, expanded, 0, expanded.text.length)
            model.selection = Sel.caret(0)
            session.snapshot(model)
            model.insert(paste, true)
            var going = false
            val took = editorThreadMillis { going = session.onEdit(model) }
            assertTrue(going)
            assertEquals(PLACES * paste.length, model.length)
            return took
        } finally {
            model.close()
        }
    }

    private companion object {
        const val WARMUPS = 2
        const val REPETITIONS = 5
        const val BOUND_KIB = 256L * 1024
    }
}
