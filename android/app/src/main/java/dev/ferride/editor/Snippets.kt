package dev.ferride.editor

import dev.ferride.core.SnippetVariable
import dev.ferride.core.expandSnippet
import dev.ferride.core.parseSnippets
import dev.ferride.core.parseSnippetsStrict

/**
 * A snippet in VS Code's format (`*.code-snippets` / `snippets/<lang>.json`):
 * `{ "Name": { "prefix": "fn", "body": ["fn ${1:name}() {", "\t$0", "}"], "description": "…" } }`.
 */
data class Snippet(
    val name: String,
    val prefixes: List<String>,
    val body: String,
    val description: String?,
    /** Pack-provided templates may expand workspace variables, but never read the system clipboard. */
    val fromExtension: Boolean = false,
)

/** A snippet body expanded for one insertion: the text and its tab stops (UTF-16 offsets into [text]). */
data class ExpandedSnippet(val text: String, val stops: List<TabStop>) {
    /**
     * A tab stop: its number (0 = final cursor) and every place it appears.
     * The first range is the one Tab selects; the rest are mirrors. An empty
     * range is `start until start`. [places] says where each range sits in the
     * body (one per range): without it, ranges that share a boundary can't tell which comes first.
     */
    data class TabStop(
        val index: Int,
        val ranges: List<IntRange>,
        val choices: List<String> = emptyList(),
        val places: List<Place> = emptyList(),
    )

    /**
     * The place of one range in the body: [id] is its number in source order (an enclosing range
     * opens before the ranges inside it) and [parent] the [id] of the range that encloses it, or -1.
     */
    data class Place(val id: Int, val parent: Int)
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
     * Parses a file to import it, all or nothing: anything that is not a snippet (an unrelated JSON
     * file, a body line that is not text, a body past the expansion limits, no entries at all)
     * throws and names the entry. [parse], which skips what it can't use, is for the files already installed.
     */
    fun parseStrict(json: String): List<Snippet> =
        parseSnippetsStrict(json).map { Snippet(it.name, it.prefixes, it.body, it.description) }

    /**
     * Expands a body. [indent] is added after every newline so a multi-line
     * snippet follows the current line's indentation; a body line's leading
     * tabs become [tab] (spaces or a tab, per `editor.insertSpaces`).
     * [variables] holds the values of `$TM_FILENAME` and friends.
     * A body that would expand past the limits (nesting, text, tab stop places, steps) throws.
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
                ExpandedSnippet.TabStop(
                    s.index,
                    s.ranges.map { it.start until it.end },
                    s.choices,
                    s.places.map { ExpandedSnippet.Place(it.id, it.parent) },
                )
            },
        )
    }
}

/**
 * What an error of the Rust core says: UniFFI's exceptions print as `msg=…`, and the user should read
 * only the message.
 */
internal fun Throwable.readableMessage(): String = (message ?: toString()).removePrefix("msg=")
