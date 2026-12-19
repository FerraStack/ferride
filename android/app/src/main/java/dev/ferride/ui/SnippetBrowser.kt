// SPDX-License-Identifier: Apache-2.0
package dev.ferride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.editor.Snippet
import dev.ferride.extensions.ExtensionManager
import dev.ferride.extensions.Pack
import dev.ferride.extensions.label
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.Languages

private data class Entry(val snippet: Snippet, val languages: List<String>) {
    val title = snippet.name.label(172)
    val prefixes = snippet.prefixes.joinToString("  ").label(512)
    val modes = languages.joinToString { Languages.displayName(it) }
    fun matches(query: String) = query.isEmpty() || title.contains(query, true) ||
        modes.contains(query, true) || snippet.prefixes.any { it.contains(query, true) }
}

/** Read the raw template before installation. Only an explicit insertion can expand variables. */
@Composable
internal fun SnippetBrowser(pack: Pack, manager: ExtensionManager, preview: Boolean, close: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val entries = remember(pack) {
        val modes = linkedMapOf<Snippet, MutableList<String>>()
        for ((language, snippets) in pack.snippets) {
            for (snippet in snippets) modes.getOrPut(snippet) { mutableListOf() }.add(language)
        }
        modes.map { Entry(it.key, it.value) }
    }
    var query by remember(pack) { mutableStateOf("") }
    var chosen by remember(pack) { mutableStateOf<Entry?>(null) }
    val list = rememberLazyListState()
    val hint = readableOn(c.descriptionForeground, c.editorBackground)
    fun back() {
        if (chosen != null) chosen = null else close()
    }
    ToolWindow(::back) {
        val row = chosen
        Row(verticalAlignment = Alignment.CenterVertically) {
            BarIcon(Icons.AutoMirrored.Filled.ArrowBack, "Back to ${if (row == null) "extension" else "snippets"}",
                c.editorForeground, size = 48.dp, onClick = ::back)
            Text(if (row == null) "Browse snippets" else "Snippet template", color = c.editorForeground,
                fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
        }
        if (row == null) {
            OutlinedTextField(
                value = query, onValueChange = { query = it.take(100) }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                placeholder = { Text("Name, prefix or language", color = readableOn(c.descriptionForeground, c.inputBackground)) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = c.inputForeground, unfocusedTextColor = c.inputForeground,
                    focusedBorderColor = c.focusBorder, unfocusedBorderColor = c.inputBorder,
                    focusedContainerColor = c.inputBackground, unfocusedContainerColor = c.inputBackground,
                ),
            )
            val filtered = remember(entries, query) { entries.filter { it.matches(query.trim()) } }
            LaunchedEffect(query) { list.scrollToItem(0) }
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f), state = list, contentPadding = PaddingValues(14.dp)) {
                if (filtered.isEmpty()) item { Text("No matching snippets", color = hint) }
                items(filtered) { row ->
                    Column(
                        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Preview template") { chosen = row }
                            .padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(row.prefixes, fontFamily = JetBrainsMonoFontFamily, fontSize = 14.sp, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = readableOn(c.textLinkForeground, c.editorBackground))
                        Text(row.title, color = c.editorForeground, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(row.modes, color = hint, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    HorizontalDivider(color = c.panelBorder)
                }
            }
        } else {
            val snippet = row.snippet
            val destination = if (preview) null else manager.insertionFile(pack, snippet)
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { Text(row.title, color = c.editorForeground, fontWeight = FontWeight.SemiBold, fontSize = 19.sp) }
                item { Text(row.modes, color = hint) }
                if (!snippet.description.isNullOrBlank()) item { Text(snippet.description.label(1024), color = hint) }
                item { Text(row.prefixes, color = c.editorForeground, fontFamily = JetBrainsMonoFontFamily, fontSize = 14.sp) }
                val pages = if (snippet.body.length <= 16_384) listOf(snippet.body) else snippet.body.chunked(4096)
                items(pages) { part ->
                    Box(Modifier.fillMaxWidth().background(c.panelBackground, RoundedCornerShape(12.dp)).padding(12.dp)) {
                        SelectionContainer {
                            HighlightedCode(part, row.languages.first(), null, c.textLinkForeground)
                        }
                    }
                }
                item {
                    Text(when {
                        preview -> "Preview only. Install the pack to use this template."
                        !pack.enabled -> "Enable the extension to use this template."
                        destination == null -> "Place the cursor in a matching file with no selection to insert here."
                        else -> "Tab stops and variables expand when you insert. The file stays unsaved."
                    }, color = hint, fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
            if (destination != null) {
                Button(
                    onClick = { manager.insert(pack, snippet) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = c.buttonBackground, contentColor = c.buttonForeground),
                ) { Text("Insert into $destination", maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}
