// SPDX-License-Identifier: Apache-2.0
package dev.ferride.workbench

import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest

/** Private, user-created shortcuts. No project file or command history is read. Call on IO. */
internal class ProjectCommands(private val directory: File, private val root: String) {
    private val file by lazy {
        val digest = MessageDigest.getInstance("SHA-256").digest(root.toByteArray())
        AtomicFile(File(directory, digest.joinToString("") { "%02x".format(it) } + ".txt"))
    }

    fun read(): List<String> = synchronized(lock) {
        val input = try {
            file.openRead()
        } catch (missing: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw missing
            return@synchronized emptyList()
        }
        input.bufferedReader().useLines { lines ->
            lines.filter(::valid).distinct().take(LIMIT).toList()
        }
    }

    fun write(commands: List<String>) = synchronized(lock) {
        require(commands.size <= LIMIT && commands.all(::valid))
        if (commands.isEmpty()) {
            file.delete()
            check(!file.baseFile.exists())
            return@synchronized
        }
        check(directory.isDirectory || directory.mkdirs())
        val stream = file.startWrite()
        try {
            stream.write(commands.distinct().joinToString("\n").toByteArray())
            file.finishWrite(stream)
        } catch (t: Exception) {
            file.failWrite(stream)
            throw t
        }
        check(read() == commands.distinct())
    }

    companion object {
        private val lock = Any()
        const val LIMIT = 16

        /** Prevent pasted newlines, editing control codes and hidden direction changes. */
        fun valid(line: String) = line.length in 1..1024 && line.isNotBlank() && line.none {
            it.isISOControl() || it.category == CharCategory.FORMAT || it == '\u2028' || it == '\u2029'
        }
    }
}
