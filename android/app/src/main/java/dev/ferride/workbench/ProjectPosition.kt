// SPDX-License-Identifier: Apache-2.0
package dev.ferride.workbench

import dev.ferride.core.LspLocation

/** One-based build diagnostics and Quick Open coordinates. No shell or URI evaluation. */
internal data class ProjectPosition(val relative: String, val line: Int, val column: Int) {
    val label get() = "$relative:$line:$column"

    fun at(path: String) = LspLocation(path, line - 1, column - 1, line - 1, column - 1)

    companion object {
        private val point = Regex("""^([^:\r\n]{1,4096}):([0-9]{1,10})(?::([0-9]{1,10}))?:?$""")
        private val python = Regex("""^File "([^"]{1,4096})", line ([0-9]{1,10})(?:, .*|$)""")

        fun parse(value: String, root: String): ProjectPosition? {
            val groups = point.matchEntire(value.trim())?.groupValues ?: return null
            val path = groups[1].removePrefix(root.trimEnd('/') + "/").removePrefix("./")
            if (path.any { it.isISOControl() || it == '\\' } ||
                path.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
            val line = groups[2].toIntOrNull() ?: return null
            val column = groups[3].ifEmpty { "1" }.toIntOrNull() ?: return null
            if (line <= 0 || column <= 0) return null
            return ProjectPosition(path, line, column)
        }

        /** Only inspect the visible screen after the user opens the sheet. Ignore prompts, URLs and parent paths. */
        fun visible(screen: String, root: String): List<ProjectPosition> = screen.lineSequence()
            .mapNotNull { raw ->
                val row = raw.trim()
                if ("$ " in row || row.startsWith("# ") || row.startsWith("> ")) return@mapNotNull null
                val trace = python.matchEntire(row)
                val candidate = if (trace != null) {
                    "${trace.groupValues[1]}:${trace.groupValues[2]}"
                } else {
                    row.removePrefix("-->").removePrefix(":::").trimStart().substringBefore(": ")
                }
                parse(candidate, root)
            }
            .distinct().take(32).toList()
    }
}
