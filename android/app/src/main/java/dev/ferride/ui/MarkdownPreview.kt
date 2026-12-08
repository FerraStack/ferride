package dev.ferride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.core.MdAlign
import dev.ferride.core.MdBlock
import dev.ferride.core.MdKind
import dev.ferride.core.MdSpan
import dev.ferride.core.StyleKind
import dev.ferride.core.markdownBlocks
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.theme.WorkbenchColors
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Markdown: Open Preview — the active Markdown file rendered like VS Code's
 * preview (its `markdown.css` sizes: 14 sp body, 2 em / 1.5 em headings with a
 * rule under h1/h2, code blocks on `textCodeBlock`, inline code in
 * `textPreformat`, quotes with a left bar, GFM tables and task lists). It
 * follows the source editor's edits; parsing (Rust, `pulldown-cmark`) runs off
 * the main thread. Nothing here runs scripts or fetches anything: it is native
 * Compose text (no WebView), raw HTML shows as literal text, and images show
 * their alt text instead of loading.
 */
@Composable
fun MarkdownPreview(state: WorkbenchState, sourcePath: String, modifier: Modifier = Modifier) {
    // One pane per file: switching preview tabs starts that file's own scroll state and parse.
    key(sourcePath) { MarkdownPane(state, sourcePath, modifier) }
}

@Composable
private fun MarkdownPane(state: WorkbenchState, sourcePath: String, modifier: Modifier) {
    val c = LocalWorkbenchColors.current
    val source = state.previewSourceModel(sourcePath)
    // Re-parse when the text changes, not when only the caret moves: `revision` also counts
    // selection changes and syntax updates, `contentRevision` counts edits.
    val contentRevision = state.allTabs.firstOrNull { it.model === source && source != null }?.contentRevision ?: 0
    // Without an open editor the file is read from disk, which Source Control's restore rewrites.
    val diskRevision = if (source == null) state.diskRevision else 0
    // Keyed by the source path as well: two closed files both have (no model, revision 0),
    // so the model and revision alone would keep showing the previous document.
    val parsed by produceState(ParsedPreview(sourcePath, emptyList()), sourcePath, source, contentRevision, diskRevision) {
        // Typing restarts this block: parse once the burst settles, later for bigger documents.
        if (contentRevision > 0) delay(editDebounceMs(source?.takeIf { !it.isClosed }?.length ?: 0))
        val parse = state.markdownParser
        val snapshot = state.markdownSnapshot
        // The text snapshot and the parse both run off the main thread.
        val result = withContext(state.markdownWorker) {
            runCatching {
                val open = source?.takeIf { !it.isClosed }?.let { m -> runCatching { snapshot(m) }.getOrNull() }
                parse(open ?: state.readPreviewSource(sourcePath))
            }.getOrDefault(emptyList())
        }
        value = ParsedPreview(sourcePath, result)
    }
    // Never show another file's blocks under this path while its own parse is pending.
    val blocks = parsed.blocks.takeIf { parsed.path == sourcePath }.orEmpty()
    val items = remember(blocks) { previewItems(blocks) }
    // The scroll position follows the file, so a tab or the docked pane that comes back resumes there.
    val saved = remember { state.previewScroll[sourcePath] }
    val list = rememberLazyListState()
    var restored by remember { mutableStateOf(saved == null) }
    LaunchedEffect(items.isNotEmpty()) {
        // The blocks arrive after the first frame; an empty list would clamp the position to the top.
        if (!restored && items.isNotEmpty() && saved != null) {
            // Two spacer items frame the blocks.
            list.scrollToItem(saved.first.coerceAtMost(items.size + 1), saved.second)
            restored = true
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (restored || saved == null) state.previewScroll[sourcePath] = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        }
    }
    LazyColumn(
        modifier.testTag(MARKDOWN_PREVIEW_TAG).fillMaxSize().background(c.editorBackground).padding(horizontal = 26.dp),
        state = list,
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        item { Spacer(Modifier.height(16.dp)) }
        itemsIndexed(items) { i, item ->
            when (item) {
                is PreviewItem.Single -> MarkdownBlock(item.block, previous = items.getOrNull(i - 1)?.last)
                is PreviewItem.Table -> MarkdownTable(item.rows)
            }
        }
        item { Spacer(Modifier.height(48.dp)) }
    }
}

/** How long typing must pause before the preview parses again: more for a bigger document. */
internal fun editDebounceMs(chars: Int): Long = (150L + chars / 2_000).coerceAtMost(1_500L)

/** What the list shows: a block, or all the rows of one table (they scroll sideways together). */
private sealed interface PreviewItem {
    /** The block that ends the item (the next one is "not first"). */
    val last: MdBlock

    class Single(val block: MdBlock) : PreviewItem {
        override val last: MdBlock get() = block
    }

    class Table(val rows: List<MdBlock>) : PreviewItem {
        override val last: MdBlock get() = rows.last()
    }
}

private fun previewItems(blocks: List<MdBlock>): List<PreviewItem> {
    val out = ArrayList<PreviewItem>(blocks.size)
    var rows = ArrayList<MdBlock>()
    fun flushTable() {
        if (rows.isNotEmpty()) out += PreviewItem.Table(rows)
        rows = ArrayList()
    }
    for (b in blocks) {
        val row = b.kind as? MdKind.TableRow
        if (row == null) {
            flushTable()
            out += PreviewItem.Single(b)
        } else {
            // A header row starts the next table.
            if (row.header) flushTable()
            rows += b
        }
    }
    flushTable()
    return out
}

/** Test tag of the rendered preview pane (a tab or the docked side pane). */
internal const val MARKDOWN_PREVIEW_TAG = "markdown-preview"

private class ParsedPreview(val path: String, val blocks: List<MdBlock>)

@Composable
private fun MarkdownBlock(block: MdBlock, previous: MdBlock?) {
    val c = LocalWorkbenchColors.current
    val quote = block.quoteDepth.toInt()
    val indent = (block.listDepth.toInt() * 20).dp
    Row(Modifier.fillMaxWidth()) {
        QuoteBars(quote)
        Column(Modifier.weight(1f).padding(start = indent)) {
            when (val k = block.kind) {
                is MdKind.Heading -> Heading(block, k.level.toInt(), first = previous == null)
                is MdKind.Paragraph -> Paragraph(block.spans, top = 0.dp)
                is MdKind.ListItem -> ListItem(block, k)
                is MdKind.Code -> CodeBlock(block)
                is MdKind.Rule -> Box(
                    Modifier.padding(vertical = 14.dp).fillMaxWidth().height(2.dp).background(c.panelBorder),
                )
                // Table rows are grouped into one scrolling table by the list (MarkdownTable).
                is MdKind.TableRow -> Unit
                is MdKind.Image -> ImagePlaceholder(block, k)
            }
        }
    }
}

/** VS Code: textBlockQuote.border bar with a tinted background, one per quote level. */
@Composable
private fun QuoteBars(depth: Int) {
    val c = LocalWorkbenchColors.current
    repeat(depth) {
        Box(Modifier.width(5.dp).heightIn(min = 22.dp).background(c.descriptionForeground.copy(alpha = 0.5f)))
        Spacer(Modifier.width(14.dp))
    }
}

/**
 * An image is never loaded: its alt text (or source) stands in for it. A link around it, as on a
 * badge, stays on the placeholder, and a web link opens like any other link.
 */
@Composable
private fun ImagePlaceholder(block: MdBlock, k: MdKind.Image) {
    val c = LocalWorkbenchColors.current
    val alt = block.spans.ifEmpty { listOf(MdSpan(k.source, bold = false, italic = false, strike = false, code = false, link = null)) }
    val spans = (listOf(MdSpan("🖼 ", bold = false, italic = false, strike = false, code = false, link = null)) + alt)
        .map { if (k.link != null) it.copy(link = k.link) else it }
    Text(
        inline(spans, c),
        color = c.descriptionForeground,
        fontSize = 14.sp,
        modifier = Modifier.padding(vertical = 6.dp),
    )
}

@Composable
private fun Heading(block: MdBlock, level: Int, first: Boolean) {
    val c = LocalWorkbenchColors.current
    val size = when (level) {
        1 -> 28.sp
        2 -> 21.sp
        3 -> 17.5.sp
        4 -> 14.sp
        5 -> 12.sp
        else -> 11.sp
    }
    Column(Modifier.padding(top = if (first) 0.dp else 18.dp, bottom = 10.dp)) {
        Text(
            inline(block.spans, c),
            color = c.editorForeground,
            fontSize = size,
            fontWeight = FontWeight.SemiBold,
            lineHeight = size * 1.25f,
        )
        if (level <= 2) {
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.panelBorder))
        }
    }
}

@Composable
private fun Paragraph(spans: List<MdSpan>, top: androidx.compose.ui.unit.Dp) {
    val c = LocalWorkbenchColors.current
    Text(
        inline(spans, c),
        color = c.editorForeground,
        fontSize = 14.sp,
        lineHeight = 22.sp,
        modifier = Modifier.padding(top = top, bottom = 12.dp),
    )
}

@Composable
private fun ListItem(block: MdBlock, k: MdKind.ListItem) {
    val c = LocalWorkbenchColors.current
    Row(Modifier.padding(bottom = 4.dp)) {
        val marker = when {
            k.checked == true -> "☑"
            k.checked == false -> "☐"
            k.ordered -> "${k.number}."
            block.listDepth.toInt() % 3 == 0 -> "•"
            block.listDepth.toInt() % 3 == 1 -> "◦"
            else -> "▪"
        }
        Text(marker, color = c.editorForeground, fontSize = 14.sp, lineHeight = 22.sp, modifier = Modifier.widthIn(min = 22.dp))
        Text(inline(block.spans, c), color = c.editorForeground, fontSize = 14.sp, lineHeight = 22.sp)
    }
}

@Composable
private fun CodeBlock(block: MdBlock) {
    val c = LocalWorkbenchColors.current
    val code = block.spans.joinToString("") { it.text }
    Box(
        Modifier
            .padding(bottom = 14.dp)
            .fillMaxWidth()
            .background(codeBlockBackground(c), RoundedCornerShape(3.dp))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(code, color = c.editorForeground, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace, softWrap = false)
    }
}

/** Test tag of a table's horizontally scrolling container. */
internal const val MARKDOWN_TABLE_TAG = "markdown-table"

/** A table cell is never narrower than this (padding included), however many columns there are. */
private val TABLE_CELL_MIN = 96.dp

/** A cell's text wraps beyond this width (padding included). */
private val TABLE_CELL_MAX = 280.dp
private val TABLE_CELL_PAD_H = 10.dp

/**
 * One GFM table. Every column is as wide as its widest cell, between [TABLE_CELL_MIN] and
 * [TABLE_CELL_MAX], and never wider than the pane (a docked preview can be narrower than the
 * cap); when the columns together are wider than the pane the whole table scrolls sideways as a
 * unit, so every header and value can be brought fully into view. A narrow table fills the pane.
 */
@Composable
private fun MarkdownTable(rows: List<MdBlock>) {
    val c = LocalWorkbenchColors.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val kinds = rows.map { it.kind as MdKind.TableRow }
    val columns = kinds.maxOf { it.cells.size }
    val natural = remember(rows, density) {
        (0 until columns).map { col ->
            val px = kinds.maxOf { k ->
                val text = k.cells.getOrNull(col).orEmpty().joinToString("") { it.text }
                val style = TextStyle(fontSize = 14.sp, fontWeight = if (k.header) FontWeight.SemiBold else FontWeight.Normal)
                measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
            }
            (with(density) { px.toDp() } + TABLE_CELL_PAD_H * 2).coerceIn(TABLE_CELL_MIN, TABLE_CELL_MAX)
        }
    }
    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        QuoteBars(rows.first().quoteDepth.toInt())
        BoxWithConstraints(Modifier.weight(1f)) {
            // A column wider than the pane would wrap its text past the edge, where no scroll shows a whole line.
            val columnWidths = natural.map { it.coerceAtMost(maxWidth.coerceAtLeast(TABLE_CELL_MIN)) }
            val total = columnWidths.fold(0.dp) { a, b -> a + b }
            // A table that fits stretches to the pane; a wider one keeps its widths and scrolls.
            val scale = if (total > 0.dp && total < maxWidth) maxWidth / total else 1f
            Box(Modifier.testTag(MARKDOWN_TABLE_TAG).horizontalScroll(rememberScrollState())) {
                Column(Modifier.border(0.5.dp, c.panelBorder)) {
                    kinds.forEach { k -> TableRow(k, columnWidths.map { it * scale }) }
                }
            }
        }
    }
}

@Composable
private fun TableRow(k: MdKind.TableRow, widths: List<Dp>) {
    val c = LocalWorkbenchColors.current
    Row(Modifier.height(IntrinsicSize.Min)) {
        widths.forEachIndexed { i, width ->
            val align = when (k.align.getOrNull(i)) {
                MdAlign.CENTER -> TextAlign.Center
                MdAlign.RIGHT -> TextAlign.End
                else -> TextAlign.Start
            }
            Box(Modifier.width(width).fillMaxHeight().border(0.5.dp, c.panelBorder)) {
                Text(
                    inline(k.cells.getOrNull(i).orEmpty(), c),
                    color = c.editorForeground,
                    fontSize = 14.sp,
                    fontWeight = if (k.header) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = align,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = TABLE_CELL_PAD_H, vertical = 6.dp),
                )
            }
        }
    }
}

/** VS Code's `textCodeBlock.background` in Dark/Light Modern. */
private fun codeBlockBackground(c: WorkbenchColors) = if (c.isDark) Color(0xFF2B2B2B) else Color(0xFFF2F2F2)

/**
 * Only web links open (in the system browser, on tap). Everything else —
 * `javascript:`, `file:`, `content:`, `intent:`, relative paths — is styled but inert.
 */
internal fun isWebLink(target: String): Boolean =
    target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)

/** Inline spans: bold/italic/strike, `code` in `textPreformat` colors, links in `textLink`. */
@Composable
private fun inline(spans: List<MdSpan>, c: WorkbenchColors): AnnotatedString {
    val uri = LocalUriHandler.current
    val link = c.textLinkForeground
    val preformat = c.token(StyleKind.ESCAPE)
    return buildAnnotatedString {
        for (s in spans) {
            val style = SpanStyle(
                fontWeight = if (s.bold) FontWeight.Bold else null,
                fontStyle = if (s.italic) FontStyle.Italic else null,
                textDecoration = if (s.strike) TextDecoration.LineThrough else null,
                fontFamily = if (s.code) FontFamily.Monospace else null,
                color = if (s.code) preformat else Color.Unspecified,
                background = if (s.code) codeBlockBackground(c) else Color.Unspecified,
            )
            val target = s.link
            if (target != null && isWebLink(target)) {
                withLink(
                    LinkAnnotation.Url(target, TextLinkStyles(SpanStyle(color = link))) { runCatching { uri.openUri(target) } },
                ) { withStyle(style) { append(s.text) } }
            } else if (target != null) {
                withStyle(style.merge(SpanStyle(color = link))) { append(s.text) }
            } else {
                withStyle(style) { append(s.text) }
            }
        }
    }
}
