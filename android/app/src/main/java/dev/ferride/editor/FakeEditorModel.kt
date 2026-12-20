package dev.ferride.editor

import dev.ferride.core.BracketMark
import dev.ferride.core.RangeReplacement
import dev.ferride.core.StyleKind
import dev.ferride.core.StyleSpan
import dev.ferride.core.ViewLine
import java.text.BreakIterator

/**
 * Pure-Kotlin [EditorModel] with a tiny regex highlighter. Used by Compose
 * previews and Robolectric screenshot tests, which run on the JVM without the
 * Rust library. Not meant for real editing (O(n) edits, snapshot undo).
 */
class FakeEditorModel(text: String, override val fileName: String) : EditorModel {
    private val sb = StringBuilder(text)

    override var isClosed: Boolean = false
        private set

    /** Like a freed native document: any use after [close] is a bug. */
    private fun live(): StringBuilder {
        check(!isClosed) { "FakeEditorModel($fileName) used after close()" }
        return sb
    }

    override fun close() {
        isClosed = true
    }
    private class Snapshot(val text: String, val cursors: Cursors, val contentVersion: Long)
    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()
    private var savedVersion = 0L
    private var contentVersion = 0L

    private fun currentSnapshot() = Snapshot(sb.toString(), cursors(), contentVersion)

    private fun advanceVersion(restored: Long? = null) {
        version++
        contentVersion = restored ?: version
    }

    override var language: String? = languageFor(fileName)

    override fun detectLanguage(): String? = languageFor(fileName).also { language = it }
    override var version: Long = 0
        private set
    private var sels: List<Sel> = listOf(Sel.caret(0))
    override var primaryIndex: Int = 0
        private set

    private fun clampSel(s: Sel) = Sel(s.anchor.coerceIn(0, length), s.head.coerceIn(0, length))

    override var selection: Sel
        get() = sels[primaryIndex]
        set(value) {
            sels = listOf(clampSel(value))
            primaryIndex = 0
        }
    override val selections: List<Sel> get() = sels

    override fun setSelections(sels: List<Sel>, primary: Int) {
        if (sels.isEmpty()) return
        val primarySel = clampSel(sels[primary.coerceIn(0, sels.lastIndex)])
        // Sort and merge overlapping ranges, like the core.
        val merged = mutableListOf<Sel>()
        for (s in sels.map(::clampSel).sortedWith(compareBy({ it.start }, { it.end }))) {
            val last = merged.lastOrNull()
            if (last != null && (s.start < last.end || s.start == last.end && s.isEmpty || s == last)) {
                val end = maxOf(last.end, s.end)
                // The earlier selection's direction stays.
                merged[merged.lastIndex] = if (last.head >= last.anchor) Sel(last.start, end) else Sel(end, last.start)
            } else {
                merged += s
            }
        }
        this.sels = merged
        primaryIndex = merged.indexOfFirst { primarySel.head in it.start..it.end }.coerceAtLeast(0)
    }

    /** Applies one edit per selection (left to right), leaving a caret after each insertion. */
    private fun editEach(edit: (Sel) -> Triple<Int, Int, String>?) {
        live()
        val before = currentSnapshot()
        var shift = 0
        var previousEnd = 0
        var changed = false
        val carets = sels.map { s ->
            val shifted = Sel(s.anchor + shift, s.head + shift)
            val e = edit(shifted) ?: return@map shifted
            // Cursors close together: a range never reaches back into the one before it (like the core).
            val a = e.first.coerceIn(previousEnd.coerceAtMost(sb.length), sb.length)
            val b = e.second.coerceIn(a, sb.length)
            val text = e.third
            if (a == b && text.isEmpty()) return@map shifted
            changed = true
            sb.replace(a, b, text)
            shift += text.length - (b - a)
            previousEnd = a + text.length
            Sel.caret(a + text.length)
        }
        if (!changed) return
        undoStack.addLast(before)
        redoStack.clear()
        advanceVersion()
        setSelections(carets, primaryIndex)
    }

    override fun replaceCodePointsAroundSelections(before: Int, after: Int, text: String, typing: Boolean) {
        // How far each cursor reaches, in units, measured in the text before the edit, like the core.
        var previousEnd = 0
        val reaches = sels.mapIndexed { i, s ->
            val from = maxOf(outOfCrlf(codePointsBack(s.start, before), -1), previousEnd)
            val next = sels.getOrNull(i + 1)?.start ?: sb.length
            previousEnd = maxOf(minOf(outOfCrlf(codePointsOn(s.end, after), 1), next), s.end)
            (s.start - from) to (previousEnd - s.end)
        }.iterator()
        editEach { s ->
            val (back, on) = reaches.next()
            Triple(s.start - back, s.end + on, text)
        }
    }

    override fun deleteAroundSelections(before: Int, after: Int) = deleteAround(
        { at -> startOfPair(at - minOf(before, at)) },
        { at -> startOfPair(at + minOf(after, sb.length - at)) },
    )

    override fun deleteCodePointsAroundSelections(before: Int, after: Int) =
        deleteAround({ at -> codePointsBack(at, before) }, { at -> codePointsOn(at, after) })

    /** [count] code points before [at], stopping at the start. */
    private fun codePointsBack(at: Int, count: Int): Int =
        sb.offsetByCodePoints(at, -count.coerceIn(0, sb.codePointCount(0, at)))

    /** [count] code points after [at], stopping at the end. */
    private fun codePointsOn(at: Int, count: Int): Int =
        sb.offsetByCodePoints(at, count.coerceIn(0, sb.codePointCount(at, sb.length)))

    override fun insertEach(texts: List<String>) {
        require(texts.size == sels.size) { "${texts.size} texts for ${sels.size} selections" }
        val next = texts.iterator()
        editEach { s -> Triple(s.start, s.end, next.next()) }
    }

    override fun deleteRanges(ranges: List<Sel>) = delete(
        ranges.filterNot { it.isEmpty }
            .map { outOfCrlf(it.start.coerceIn(0, length), -1) to outOfCrlf(it.end.coerceIn(0, length), 1) },
    )

    /** The fake keeps the text it was given: no line-ending conversion. */
    override fun normalizeEol(text: String): String = text

    /** An offset between the halves of a surrogate pair means the pair's start, as in the core. */
    private fun startOfPair(at: Int): Int =
        if (at > 0 && at < sb.length && sb[at].isLowSurrogate() && sb[at - 1].isHighSurrogate()) at - 1 else at

    /** An offset inside `\r\n` moves by [step]: a deletion never splits the pair. */
    private fun outOfCrlf(at: Int, step: Int): Int =
        if (at > 0 && at < sb.length && sb[at - 1] == '\r' && sb[at] == '\n') at + step else at

    /** The core's `delete_around`: cursors left to right, every offset in the text before the edit. */
    private fun deleteAround(from: (Int) -> Int, to: (Int) -> Int) {
        live()
        val spans = mutableListOf<Pair<Int, Int>>()
        var previousEnd = 0
        sels.forEachIndexed { i, s ->
            // Never back into what the cursor before it keeps or deletes.
            val left = maxOf(outOfCrlf(from(s.start).coerceAtMost(s.start), -1), previousEnd).coerceAtMost(s.start)
            // Never into the next cursor's selected text.
            val next = sels.getOrNull(i + 1)?.start ?: sb.length
            val reach = to(s.end)
            val right = if (reach <= s.end) s.end else maxOf(minOf(outOfCrlf(reach, 1), next), s.end)
            previousEnd = right
            spans += left to s.start
            spans += s.end to right
        }
        delete(spans)
    }

    /** Deletes [spans] as one undo step; the selections move with the text. */
    private fun delete(spans: List<Pair<Int, Int>>) {
        live()
        val merged = mutableListOf<Pair<Int, Int>>()
        for (span in spans.filter { it.first < it.second }.sortedBy { it.first }) {
            val last = merged.lastOrNull()
            if (last != null && span.first <= last.second) {
                merged[merged.lastIndex] = last.first to maxOf(last.second, span.second)
            } else {
                merged += span
            }
        }
        if (merged.isEmpty()) return
        val snapshot = currentSnapshot()
        fun moved(at: Int): Int {
            var gone = 0
            for ((start, end) in merged) {
                if (at < start) break
                if (at <= end) return start - gone
                gone += end - start
            }
            return at - gone
        }
        val after = sels.map { Sel(moved(it.anchor), moved(it.head)) }
        // Last to first, so the offsets of the spans still to go stay valid.
        for ((start, end) in merged.asReversed()) sb.delete(start, end)
        undoStack.addLast(snapshot)
        redoStack.clear()
        advanceVersion()
        setSelections(after, primaryIndex)
    }

    override val lineCount: Int get() = live().count { it == '\n' } + 1
    override val length: Int get() = live().length
    override val isDirty: Boolean get() = contentVersion != savedVersion
    override val canUndo: Boolean get() = undoStack.isNotEmpty()
    override val canRedo: Boolean get() = redoStack.isNotEmpty()

    override fun text(): String = live().toString()

    override fun lineStart(line: Int): Int {
        live()
        if (line <= 0) return 0
        var l = 0
        for (i in sb.indices) {
            if (sb[i] == '\n') {
                l++
                if (l == line) return i + 1
            }
        }
        return sb.length
    }

    override fun lineEnd(line: Int): Int {
        val start = lineStart(line)
        val nl = sb.indexOf("\n", start)
        return if (nl < 0) sb.length else nl
    }

    override fun lineOfOffset(offset: Int): Int {
        live()
        val o = offset.coerceIn(0, sb.length)
        var line = 0
        for (i in 0 until o) if (sb[i] == '\n') line++
        return line
    }

    override fun offsetAt(line: Int, column: Int): Int {
        if (line >= lineCount) return sb.length
        return (lineStart(line) + column.coerceAtLeast(0)).coerceAtMost(lineEnd(line))
    }

    override fun textRange(start: Int, end: Int): String {
        val a = minOf(start, end).coerceIn(0, sb.length)
        val b = maxOf(start, end).coerceIn(0, sb.length)
        return sb.substring(a, b)
    }

    override fun wordAt(offset: Int): Sel {
        val isWord = { c: Char -> c.isLetterOrDigit() || c == '_' }
        var s = offset.coerceIn(0, sb.length)
        var e = s
        while (s > 0 && isWord(sb[s - 1])) s--
        while (e < sb.length && isWord(sb[e])) e++
        return Sel(s, e)
    }

    override fun viewport(firstLine: Int, count: Int): List<ViewLine> {
        val lines = live().toString().split('\n')
        val end = minOf(lines.size, firstLine + count)
        if (firstLine >= end) return emptyList()
        var offset = lines.take(firstLine).sumOf { it.length + 1 }
        // Bracket depth: naive count from the top (fine for previews/tests).
        var depth = 0
        lines.take(firstLine).forEach { l -> depth = bracketsOf(l, highlight(l), depth).second }
        return (firstLine until end).map { i ->
            val text = lines[i]
            val spans = highlight(text)
            val (marks, after) = bracketsOf(text, spans, depth)
            depth = after
            ViewLine(i, text, offset, spans, marks).also { offset += text.length + 1 }
        }
    }

    private fun bracketsOf(text: String, spans: List<StyleSpan>, depthIn: Int): Pair<List<BracketMark>, Int> {
        var depth = depthIn
        val marks = mutableListOf<BracketMark>()
        text.forEachIndexed { i, c ->
            if (spans.any { (it.kind == StyleKind.STRING || it.kind == StyleKind.COMMENT) && i >= it.start && i < it.end }) return@forEachIndexed
            when (c) {
                '(', '[', '{' -> { marks += BracketMark(i, depth); depth++ }
                ')', ']', '}' -> { depth = maxOf(0, depth - 1); marks += BracketMark(i, depth) }
            }
        }
        return marks to depth
    }

    private fun snapshot() {
        undoStack.addLast(currentSnapshot())
        redoStack.clear()
    }

    override fun replace(start: Int, end: Int, text: String, typing: Boolean): Int {
        live()
        val a = minOf(start, end).coerceIn(0, sb.length)
        val b = maxOf(start, end).coerceIn(0, sb.length)
        snapshot()
        sb.replace(a, b, text)
        advanceVersion()
        selection = Sel.caret(a + text.length)
        return a + text.length
    }

    override fun replaceBatch(edits: List<RangeReplacement>): Boolean {
        val doc = live()
        fun boundary(pos: Int) = pos in 0..doc.length && (pos == 0 || pos == doc.length ||
            (!doc[pos].isLowSurrogate() && !(doc[pos - 1] == '\r' && doc[pos] == '\n')))
        if (edits.isEmpty()) return true
        val out = StringBuilder(doc.length)
        var at = 0
        for (edit in edits.sortedBy { it.start }) {
            if (edit.start < at || edit.end < edit.start || !boundary(edit.start) || !boundary(edit.end)) return false
            out.append(doc, at, edit.start).append(edit.text)
            at = edit.end
        }
        out.append(doc, at, doc.length)
        replace(0, doc.length, out.toString(), false)
        return true
    }

    /** Calls to [replaceJoined] and [replaceEachJoined] so far (what a test counts per edit). */
    internal var writes = 0L

    override fun replaceJoined(start: Int, end: Int, text: String): Int {
        live()
        writes++
        val a = minOf(start, end).coerceIn(0, sb.length)
        val b = maxOf(start, end).coerceIn(0, sb.length)
        // No snapshot of its own: Undo goes back to before the edit it follows.
        sb.replace(a, b, text)
        advanceVersion()
        selection = Sel.caret(a + text.length)
        return a + text.length
    }

    /** Like the core: every range takes [text] at once, in one pass over the text; overlapping ranges are refused. */
    override fun replaceEachJoined(ranges: List<Sel>, text: String): Int {
        val doc = live()
        writes++
        val sorted = ranges.map { Sel(it.start.coerceIn(0, doc.length), it.end.coerceIn(0, doc.length)) }
            .sortedWith(compareBy({ it.start }, { it.end }))
        if (sorted.isEmpty()) return text.length
        val out = StringBuilder(doc.length + sorted.size * text.length)
        var at = 0
        var caret = 0
        for (r in sorted) {
            require(r.start >= at) { "ranges overlap at ${r.start}" }
            out.append(doc, at, r.start).append(text)
            at = r.end
            caret = out.length
        }
        out.append(doc, at, doc.length)
        doc.setLength(0)
        doc.append(out)
        advanceVersion()
        selection = Sel.caret(caret)
        return text.length
    }

    override fun setSelectionAfterEdit(sel: Sel) {
        live()
        // Undo stores the selection as it is when it runs, which is what Redo gives back: nothing to record.
        selection = sel
    }

    override fun insert(text: String, typing: Boolean) = editEach { s -> Triple(s.start, s.end, text) }

    override fun newline() = editEach { s ->
        val line = lineOfOffset(s.start)
        val indent = textRange(lineStart(line), lineEnd(line)).takeWhile { it == ' ' || it == '\t' }
        Triple(s.start, s.end, "\n$indent")
    }

    override fun graphemeBefore(offset: Int): Int {
        val o = offset.coerceIn(0, live().length)
        if (o == 0) return 0
        val it = BreakIterator.getCharacterInstance().apply { setText(sb.toString()) }
        return it.preceding(o).coerceAtLeast(0)
    }

    override fun graphemeAfter(offset: Int): Int {
        val o = offset.coerceIn(0, live().length)
        if (o == sb.length) return o
        val it = BreakIterator.getCharacterInstance().apply { setText(sb.toString()) }
        return it.following(o).let { if (it == BreakIterator.DONE) sb.length else it }
    }

    override fun backspace() = editEach { s ->
        when {
            !s.isEmpty -> Triple(s.start, s.end, "")
            s.head > 0 -> Triple(sb.offsetByCodePoints(s.head, -1), s.head, "")
            else -> null
        }
    }

    override fun deleteForward() = editEach { s ->
        when {
            !s.isEmpty -> Triple(s.start, s.end, "")
            s.head < sb.length -> Triple(s.head, graphemeAfter(s.head), "")
            else -> null
        }
    }

    override fun undo(): Boolean {
        val snapshot = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(currentSnapshot())
        restore(snapshot)
        return true
    }

    override fun redo(): Boolean {
        val snapshot = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(currentSnapshot())
        restore(snapshot)
        return true
    }

    private fun restore(snapshot: Snapshot) {
        sb.setLength(0)
        sb.append(snapshot.text)
        advanceVersion(snapshot.contentVersion)
        setSelections(snapshot.cursors.all, snapshot.cursors.primary)
    }

    override fun sealUndoGroup() {
        live()
    }

    override fun captureSavePoint(): Long {
        live()
        return contentVersion
    }

    override fun markSaved(version: Long) {
        live()
        if (version <= this.version) savedVersion = if (version == this.version) contentVersion else version
    }

    private fun highlight(line: String): List<StyleSpan> {
        val spans = mutableListOf<StyleSpan>()
        val taken = BooleanArray(line.length)
        fun add(range: IntRange, kind: StyleKind) {
            if (range.isEmpty() || range.any { taken[it] }) return
            range.forEach { taken[it] = true }
            spans += StyleSpan(range.first, range.last + 1, kind, 0)
        }
        val commentStart = when (language) {
            "python" -> line.indexOf('#')
            "markdown", "json", null -> -1
            else -> line.indexOf("//")
        }
        if (language == "markdown" && line.startsWith("#")) {
            add(line.indices, StyleKind.HEADING)
            return spans
        }
        STRING.findAll(line).forEach { m ->
            if (commentStart < 0 || m.range.first < commentStart) add(m.range, StyleKind.STRING)
        }
        if (commentStart >= 0 && !taken[commentStart]) add(commentStart until line.length, StyleKind.COMMENT)
        val keywords = KEYWORDS[language].orEmpty()
        WORD.findAll(line).forEach { m ->
            val w = m.value
            val next = line.getOrNull(m.range.last + 1)
            val kind = when {
                w in keywords -> StyleKind.KEYWORD
                w in CONSTANTS -> StyleKind.CONSTANT
                w.first().isDigit() -> StyleKind.NUMBER
                next == '(' || next == '!' -> StyleKind.FUNCTION
                w.first().isUpperCase() -> StyleKind.TYPE
                else -> null
            }
            if (kind != null) add(m.range, kind)
        }
        return spans.sortedBy { it.start }
    }

    companion object {
        private val STRING = Regex("\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*'")
        private val WORD = Regex("[A-Za-z_][A-Za-z0-9_]*|\\d+(?:\\.\\d+)?")
        private val CONSTANTS = setOf("true", "false", "None", "True", "False", "null", "undefined")
        private val KEYWORDS = mapOf(
            "rust" to setOf(
                "fn", "let", "mut", "pub", "use", "mod", "struct", "enum", "impl", "trait", "for", "in",
                "while", "loop", "if", "else", "match", "return", "self", "Self", "const", "static", "where",
                "async", "await", "move", "ref", "crate", "super", "type", "as", "break", "continue",
            ),
            "python" to setOf(
                "def", "class", "return", "if", "elif", "else", "for", "while", "in", "import", "from",
                "as", "with", "try", "except", "finally", "raise", "lambda", "yield", "pass", "and", "or",
                "not", "is", "async", "await", "self",
            ),
            "javascript" to JS_KEYWORDS,
            "typescript" to JS_KEYWORDS + setOf("interface", "type", "enum", "implements", "readonly", "number", "string", "boolean"),
            "typescriptreact" to JS_KEYWORDS + setOf("interface", "type"),
        )

        private val JS_KEYWORDS: Set<String>
            get() = setOf(
                "function", "const", "let", "var", "return", "if", "else", "for", "while", "of", "in",
                "import", "from", "export", "default", "class", "extends", "new", "this", "async", "await",
                "try", "catch", "throw", "typeof",
            )

        fun languageFor(fileName: String): String? = when (fileName.substringAfterLast('.', "").lowercase()) {
            "rs" -> "rust"
            "py" -> "python"
            "js", "mjs", "cjs", "jsx" -> "javascript"
            "ts", "mts", "cts" -> "typescript"
            "tsx" -> "typescriptreact"
            "json" -> "json"
            "md", "markdown" -> "markdown"
            "c" -> "c"
            "h", "cpp", "cc", "cxx", "hpp" -> "cpp"
            "go" -> "go"
            "java" -> "java"
            "kt", "kts" -> "kotlin"
            "html", "htm" -> "html"
            "css" -> "css"
            "yaml", "yml" -> "yaml"
            "toml" -> "toml"
            "sh", "bash", "zsh" -> "shellscript"
            "sql" -> "sql"
            else -> null
        }
    }
}
