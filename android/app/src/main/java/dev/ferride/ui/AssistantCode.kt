package dev.ferride.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.sp
import dev.ferride.core.Document
import dev.ferride.core.ViewLine
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.Languages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A coarse range repeated in each review pane. Keep offsets in Android's UTF-16 units. */
internal fun changedRange(text: String, other: String): IntRange {
    val start = text.commonPrefixWith(other).length
    val suffix = text.substring(start).commonSuffixWith(other.substring(start)).length
    return start until (text.length - suffix)
}

private fun languageId(label: String): String = when (val id = label.lowercase()) {
    "py" -> "python"
    "rs" -> "rust"
    "js", "jsx" -> "javascript"
    "ts" -> "typescript"
    "tsx" -> "typescriptreact"
    "c++" -> "cpp"
    "sh", "bash", "shell" -> "shellscript"
    "kt", "kts" -> "kotlin"
    "md" -> "markdown"
    "yml" -> "yaml"
    else -> id
}

/** One bounded, temporary core document. No workspace, language server or file access. */
internal fun chatSyntax(text: String, language: String): List<ViewLine> {
    val lang = Languages.get(languageId(language)) ?: return emptyList()
    if (text.length > 16_384 || text.count { it == '\n' } >= 512) return emptyList()
    val doc = Document(text, lang.iconFile)
    return try {
        if (doc.language() != lang.id) doc.setLanguage(lang.id)
        doc.viewport(0, doc.lineCount()).takeIf { result -> result.sumOf { it.spans.size } <= 2048 }.orEmpty()
    } finally {
        doc.close()
    }
}

@Composable
internal fun AssistantCode(text: String, language: String, change: IntRange?, accent: Color) {
    val c = LocalWorkbenchColors.current
    var lines by remember(text, language) { mutableStateOf(emptyList<ViewLine>()) }
    LaunchedEffect(text, language) {
        // Do not reparse every arriving token. Plain text stays selectable while parsing.
        if (change == null) delay(220)
        lines = withContext(Dispatchers.Default) {
            try {
                chatSyntax(text, language)
            } catch (_: Exception) {
                emptyList()
            }
        }
    }
    val background = c.panelBackground.compositeOver(c.editorBackground)
    val body = remember(text, lines, c, change, accent) {
        val highlight = accent.copy(alpha = .19f).compositeOver(background)
        val colors = mutableMapOf<Pair<Color, Boolean>, Color>()
        buildAnnotatedString {
            append(text)
            if (change != null && !change.isEmpty()) {
                addStyle(SpanStyle(background = highlight), change.first, change.last + 1)
            }
            for (line in lines) for (s in line.spans) {
                val start = line.startOffset + s.start
                val end = line.startOffset + s.end
                if (start < 0 || end > text.length || end <= start) continue
                val custom = if (c.kindColors) null else c.tokenStyles.color(s.scope)
                val token = custom?.let { Color(it) } ?: c.token(s.kind)
                val changed = change != null && !change.isEmpty() && start <= change.last && end > change.first
                val ink = colors.getOrPut(token to changed) { readableOn(token, if (changed) highlight else background) }
                addStyle(SpanStyle(color = ink), start, end)
            }
        }
    }
    Text(body, color = readableOn(c.editorForeground, background), fontFamily = JetBrainsMonoFontFamily,
        fontSize = 13.sp, lineHeight = 20.sp)
}
