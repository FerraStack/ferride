package dev.ferride.extensions

import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

/** Private, fixed file names. No extension can overwrite settings or the user's own snippets. */
internal class ExtensionStore(private val dir: File) {
    private fun file(id: String): AtomicFile {
        require(id.matches(Regex("[a-z0-9][a-z0-9_-]{0,79}[.][a-z0-9][a-z0-9_-]{0,79}")))
        return AtomicFile(File(dir, "$id.json"))
    }

    private fun load(id: String): JSONObject = file(id).openRead().use {
        JSONObject(it.readLimited(Vsix.MAX_RECORD).decodeToString(throwOnInvalidSequence = true))
    }

    fun installed(onError: (String) -> Unit): List<Pack> =
        dir.listFiles().orEmpty().filter { it.name.endsWith(".json") && it.isFile }
            .sortedBy { it.name }.take(32).mapNotNull { entry ->
                try {
                    val id = entry.nameWithoutExtension
                    Vsix.restore(load(id)).also { require(it.id == id) }
                } catch (_: Exception) {
                    onError(entry.nameWithoutExtension)
                    null
                }
            }

    private fun publish(id: String, bytes: ByteArray) {
        require(dir.isDirectory || dir.mkdirs()) { "Cannot create extension storage" }
        val target = file(id)
        val others = dir.listFiles().orEmpty().filter { it.name.endsWith(".json") && it.name != "$id.json" }
        require(others.size < 32 && others.sumOf { it.length() } + bytes.size <= 32L * 1024 * 1024 &&
            bytes.size <= Vsix.MAX_RECORD) { "Remove an unused extension to free space" }
        val output = target.startWrite()
        try {
            output.write(bytes)
            target.finishWrite(output)
        } catch (e: Exception) {
            target.failWrite(output)
            throw e
        }
    }

    fun install(candidate: Candidate) = publish(candidate.pack.id, candidate.record)

    fun enable(id: String, enabled: Boolean) =
        publish(id, load(id).put("enabled", enabled).toString().encodeToByteArray())

    fun remove(id: String) {
        val target = file(id)
        target.delete()
        check(!target.baseFile.exists()) { "Could not remove extension" }
    }
}
