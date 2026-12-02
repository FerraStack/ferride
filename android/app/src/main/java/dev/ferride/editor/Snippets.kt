package dev.ferride.editor

import dev.ferride.core.SnippetVariable
import dev.ferride.core.expandSnippet
import dev.ferride.core.parseSnippets

/**
 * A snippet in VS Code's format (`*.code-snippets` / `snippets/<lang>.json`):
 * `{ "Name": { "prefix": "fn", "body": ["fn ${1:name}() {", "\t$0", "}"], "description": "…" } }`.
 */
data class Snippet(val name: String, val prefixes: List<String>, val body: String, val description: String?)

/** A snippet body expanded for one insertion: the text and its tab stops (UTF-16 offsets into [text]). */
data class ExpandedSnippet(val text: String, val stops: List<TabStop>) {
    /**
     * A tab stop: its number (0 = final cursor) and every place it appears.
     * The first range is the one Tab selects; the rest are mirrors. An empty
     * range is `start until start`.
     */
    data class TabStop(val index: Int, val ranges: List<IntRange>, val choices: List<String> = emptyList())
}

/**
 * VS Code snippets. Parsing and expansion (tab stops, placeholders, choices,
 * variables, escapes) live in the Rust core (`ferride_workspace::snippets`).
 */
object Snippets {
    /** Parses a VS Code snippets file (JSONC). Entries without a body are skipped; a malformed file throws. */
    fun parse(json: String): List<Snippet> =
        parseSnippets(json).map { Snippet(it.name, it.prefixes, it.body, it.description) }

    /**
     * Expands a body. [indent] is added after every newline so a multi-line
     * snippet follows the current line's indentation; a body line's leading
     * tabs become [tab] (spaces or a tab, per `editor.insertSpaces`).
     * [variables] holds the values of `$TM_FILENAME` and friends.
     */
    fun expand(
        body: String,
        indent: String = "",
        tab: String = "\t",
        variables: Map<String, String> = emptyMap(),
    ): ExpandedSnippet {
        val e = expandSnippet(body, indent, tab, variables.map { (name, value) -> SnippetVariable(name, value) })
        return ExpandedSnippet(
            e.text,
            e.stops.map { s ->
                ExpandedSnippet.TabStop(s.index, s.ranges.map { it.start until it.end }, s.choices)
            },
        )
    }
}
