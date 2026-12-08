package dev.ferride.editor.resources

import android.app.Activity
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.RustEditorModel
import dev.ferride.editor.Snippets
import java.io.Closeable
import java.io.File
import java.util.Locale
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/*
 * The snippet cases that cost the most on the editor thread. The classes of this package run only with
 * `-Pferride.snippetResources`, which gives each of them a JVM of its own (`forkEvery = 1`, a fixed and
 * pre-touched heap), so what one measures does not depend on any other test. One test per class: a case
 * is a process.
 */

/** `$1` 4,095 times and the final stop: 4,096 ranges, the most one snippet may have. */
internal const val PLACES = 4095

internal fun mostMirrored() = Snippets.expand("\$1".repeat(PLACES) + "\$0")

/** The view over the app's own (Rust) document, with the snippet inserted and its keyboard open. */
internal class MirroredEditor : Closeable {
    private val controller: ActivityController<Activity> = Robolectric.buildActivity(Activity::class.java).setup()
    val view = CodeEditorView(controller.get()).apply { magnifierEnabled = false }
    val model = RustEditorModel.create("\n", "a.rs")
    val ended = mutableListOf<String>()
    val keyboard: InputConnection

    init {
        view.setModel(model)
        controller.get().setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        view.onSnippetEnded = { ended += it }
        view.insertSnippet(mostMirrored())
        assertTrue(view.snippetActive)
        keyboard = view.onCreateInputConnection(EditorInfo())
    }

    override fun close() {
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        model.close()
    }
}

/** Milliseconds [work] took on this thread, which has to be the editor's: the main looper's. */
internal fun editorThreadMillis(work: () -> Unit): Double {
    assertTrue("measured on the editor thread", Looper.getMainLooper().isCurrentThread)
    val start = System.nanoTime()
    work()
    return (System.nanoTime() - start) / 1e6
}

private fun statusKiB(field: String): Long =
    File("/proc/self/status").readLines().first { it.startsWith("$field:") }.filter { it.isDigit() }.toLong()

/** How far this process's resident memory rose above where it was while [work] ran, in KiB. */
internal fun peakResidentGrowthKiB(work: () -> Unit): Long {
    System.gc()
    // "5" resets the peak (VmHWM) to what is resident now.
    File("/proc/self/clear_refs").writeText("5")
    val before = statusKiB("VmRSS")
    work()
    return statusKiB("VmHWM") - before
}

private fun ms(value: Double) = String.format(Locale.US, "%.1f", value)

internal fun summary(samples: List<Double>): String {
    val sorted = samples.sorted()
    val median = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    return "min ${ms(sorted.first())} / median ${ms(median)} / max ${ms(sorted.last())} ms, " +
        "in order [${samples.joinToString { ms(it) }}]"
}

/** One line of CI output, with the conditions it was measured under. */
internal fun report(case: String, text: String) {
    val cpu = File("/proc/cpuinfo").readLines().firstOrNull { it.startsWith("model name") }?.substringAfter(": ")
    val pid = statusKiB("Pid")
    val runtime = Runtime.getRuntime()
    println(
        "snippet resource [$case]: pid $pid, runner image ${System.getenv("ImageOS")} ${System.getenv("ImageVersion")}, " +
            "$cpu, ${runtime.availableProcessors()} processors, JVM ${System.getProperty("java.version")} " +
            "(Robolectric, not a device), heap ${runtime.maxMemory() / (1 shl 20)} MiB. $text",
    )
}
