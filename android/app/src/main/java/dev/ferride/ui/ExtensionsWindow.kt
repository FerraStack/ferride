package dev.ferride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.extensions.Category
import dev.ferride.extensions.ExtensionManager
import dev.ferride.extensions.Listing
import dev.ferride.extensions.Pack
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.SideView
import dev.ferride.workbench.WorkbenchState

@Composable
internal fun ExtensionsWindow(state: WorkbenchState) {
    val manager = state.extensions
    val c = LocalWorkbenchColors.current
    val preview = manager.preview?.pack
    fun back() = if (preview == null) manager.close() else manager.dismissPreview()
    ToolWindow(::back) {
        Row(
            Modifier.fillMaxWidth().background(c.sideBarBackground).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BarIcon(Icons.AutoMirrored.Filled.ArrowBack, "Back", c.sideBarForeground, size = 48.dp, onClick = ::back)
            Text(
                if (preview == null) "Extensions" else "Review extension", color = c.sideBarForeground,
                modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
            )
            if (preview == null) {
                TextButton(
                    onClick = { manager.picker?.invoke() }, enabled = manager.picker != null && manager.busy == null,
                    modifier = Modifier.testTag("choose-vsix"),
                ) { Text("Import VSIX", color = c.textLinkForeground) }
            }
        }
        manager.busy?.let {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = c.focusBorder)
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = c.editorForeground, fontSize = 13.sp)
        }
        manager.error?.let { Text(it, Modifier.padding(14.dp), color = c.errorForeground, fontSize = 14.sp, maxLines = 4) }
        manager.message?.let { Text(it, Modifier.padding(14.dp), color = c.textLinkForeground, fontSize = 14.sp) }
        if (preview != null) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(14.dp)) {
                item { PackDetail(manager, preview, true, state.settings.colorTheme) }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            ) {
                TextButton(onClick = manager::dismissPreview, enabled = manager.busy == null) {
                    Text("Cancel", color = c.editorForeground)
                }
                ExtensionButton(if (manager.installed.any { it.id == preview.id }) "Replace" else "Install",
                    manager.busy == null, manager::install)
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExtensionChip("Open VSX", !manager.showInstalled) { manager.tab(false) }
                ExtensionChip("Installed (${manager.installed.size})", manager.showInstalled) { manager.tab(true) }
            }
            if (manager.showInstalled) {
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (manager.installed.isEmpty()) {
                        item {
                            Text("No extensions installed", color = c.editorForeground, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Text("Browse Open VSX or import a .vsix file from your device.", color = readableOn(c.descriptionForeground, c.editorBackground), fontSize = 14.sp)
                        }
                    }
                    items(manager.installed, key = { it.id }) { PackDetail(manager, it, false, state.settings.colorTheme) }
                    item {
                        TextButton(onClick = { manager.close(); state.showView(SideView.Languages) }) {
                            Text("Configure language servers", color = c.textLinkForeground)
                        }
                    }
                }
            } else {
                Catalog(manager, Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
private fun ExtensionButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val c = LocalWorkbenchColors.current
    Button(
        onClick, enabled = enabled, shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 17.dp, vertical = 8.dp),
        colors = ButtonDefaults.buttonColors(containerColor = c.buttonBackground, contentColor = c.buttonForeground),
    ) { Text(label, maxLines = 1, fontSize = 14.sp) }
}

@Composable
private fun ExtensionChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalWorkbenchColors.current
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label, fontSize = 13.sp) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = c.buttonBackground, selectedLabelColor = c.buttonForeground, labelColor = c.editorForeground,
        ),
    )
}

@Composable
private fun Catalog(manager: ExtensionManager, modifier: Modifier) {
    val c = LocalWorkbenchColors.current
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    val ready = manager.busy == null
    fun search() {
        focus.clearFocus()
        manager.search()
    }
    val results = manager.results
    LaunchedEffect(manager.category, results == null, results?.firstOrNull()) { list.scrollToItem(0) }
    LazyColumn(modifier, state = list, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            OutlinedTextField(
                value = manager.query, onValueChange = { manager.filters(manager.category, it) },
                modifier = Modifier.fillMaxWidth().testTag("open-vsx-query"), singleLine = true, readOnly = !ready,
                placeholder = { Text("Search ${manager.category.name.lowercase()}", color = readableOn(c.descriptionForeground, c.inputBackground)) },
                trailingIcon = {
                    IconButton(onClick = ::search, enabled = ready) {
                        Icon(Icons.Default.Search, "Search Open VSX", tint = c.textLinkForeground)
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = c.inputForeground, unfocusedTextColor = c.inputForeground,
                    focusedBorderColor = c.focusBorder, unfocusedBorderColor = c.inputBorder,
                    focusedContainerColor = c.inputBackground, unfocusedContainerColor = c.inputBackground,
                ),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Category.entries.forEach { category ->
                    ExtensionChip(category.name, manager.category == category) { manager.filters(category, manager.query) }
                }
            }
            Text(
                "Color themes and snippets only. Search sends your query to Open VSX. Preview downloads the package for a compatibility check.",
                color = readableOn(c.descriptionForeground, c.editorBackground), fontSize = 13.sp, lineHeight = 18.sp,
            )
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (results == null) "Featured" else "Search results", Modifier.weight(1f),
                    fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = c.editorForeground)
                TextButton(enabled = ready, onClick = {
                    if (results == null) search() else manager.filters(manager.category, "")
                }) { Text(if (results == null) "Search catalog" else "Clear", color = c.textLinkForeground) }
            }
            if (results != null) Text("Some results may require the VS Code runtime.", color = readableOn(c.descriptionForeground, c.editorBackground), fontSize = 12.sp)
        }
        if (results?.isEmpty() == true) item { Text("No matches. Try another search.", color = c.editorForeground) }
        items(results ?: manager.category.picks, key = { it.release.id }) { item ->
            CatalogListing(item, manager)
        }
        if (manager.hasMore) item {
            TextButton(onClick = { manager.search(more = true) }, enabled = ready) { Text("More results", color = c.textLinkForeground) }
        }
    }
}

@Composable
private fun CatalogListing(item: Listing, manager: ExtensionManager) {
    val c = LocalWorkbenchColors.current
    Column(
        Modifier.fillMaxWidth().background(c.sideBarBackground, RoundedCornerShape(14.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Extension, null, tint = c.textLinkForeground, modifier = Modifier.size(22.dp))
            Text(item.title, color = c.sideBarForeground, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text("${item.release.publisher}  ·  v${item.release.version}", color = readableOn(c.descriptionForeground, c.sideBarBackground), fontSize = 13.sp)
        if (item.description.isNotBlank()) {
            Text(item.description, fontSize = 14.sp, lineHeight = 19.sp, color = c.sideBarForeground, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        val installed = manager.installed.any { it.release.id == item.release.id && it.release.version == item.release.version && it.fromRegistry }
        if (installed) {
            TextButton(onClick = { manager.tab(true) }) { Text("Manage", color = c.textLinkForeground) }
        } else {
            ExtensionButton("Preview", manager.busy == null) { manager.review(item) }
        }
    }
}

@Composable
private fun PackDetail(manager: ExtensionManager, pack: Pack, preview: Boolean, active: String) {
    val c = LocalWorkbenchColors.current
    var license by remember(pack.id) { mutableStateOf(false) }
    var browse by remember(pack.id) { mutableStateOf(false) }
    var remove by remember(pack.id) { mutableStateOf(false) }
    val ready = manager.busy == null
    val previous = if (preview) manager.installed.find { it.id == pack.id } else null
    Column(Modifier.fillMaxWidth().background(c.sideBarBackground, RoundedCornerShape(14.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(pack.title, color = c.sideBarForeground, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        Text("${pack.id}  ·  v${pack.release.version}", fontSize = 13.sp, color = readableOn(c.descriptionForeground, c.sideBarBackground))
        Text(
            if (pack.fromRegistry) "Open VSX · SHA-256 checked" else "Local VSIX · publisher unverified",
            color = readableOn(if (pack.fromRegistry) c.textLinkForeground else c.warningForeground, c.sideBarBackground), fontSize = 13.sp,
        )
        if (previous != null) {
            Text("This replaces v${previous.release.version} from ${if (previous.fromRegistry) "Open VSX" else "a local file"}.",
                color = readableOn(c.warningForeground, c.sideBarBackground), fontSize = 14.sp)
        }
        if (!preview) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (pack.enabled) "Enabled" else "Disabled", Modifier.weight(1f), color = c.sideBarForeground)
                Switch(pack.enabled, { manager.enable(pack) }, enabled = ready, modifier = Modifier.testTag("enabled-${pack.id}"))
            }
        }
        if (pack.themes.isNotEmpty()) {
            Text("Color themes", color = c.sideBarForeground, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            pack.themes.forEach { theme ->
                Row(Modifier.fillMaxWidth().background(theme.editorBackground, RoundedCornerShape(9.dp)).padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(theme.name.substringBeforeLast(" · "), color = readableOn(theme.editorForeground, theme.editorBackground), fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                            listOf(theme.editorForeground, theme.textLinkForeground, theme.buttonBackground, theme.errorForeground).forEach { color ->
                                Box(Modifier.size(12.dp).background(color, CircleShape).border(0.5.dp, theme.editorForeground.copy(alpha = 0.4f), CircleShape))
                            }
                        }
                    }
                    if (!preview && pack.enabled) {
                        TextButton(onClick = { manager.applyTheme(theme.name) }, enabled = ready) {
                            Text(if (active == theme.name) "Active" else "Use", color = readableOn(theme.editorForeground, theme.editorBackground))
                        }
                    }
                }
            }
        }
        if (pack.snippets.isNotEmpty()) {
            Text(if (pack.snippetCount == 1) "1 snippet" else "${pack.snippetCount} snippets", color = c.sideBarForeground, fontWeight = FontWeight.SemiBold)
            Text(pack.snippets.keys.joinToString(), color = readableOn(c.descriptionForeground, c.sideBarBackground), fontSize = 13.sp)
            pack.snippets.values.first().take(3).forEach { snippet ->
                Text(snippet.prefixes.joinToString("  ") + "  ·  " + snippet.name,
                    color = c.textLinkForeground, fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = { browse = true }) {
                Text("Browse snippets", color = readableOn(c.textLinkForeground, c.sideBarBackground))
            }
            Text("Type a prefix in the editor or run Insert Snippet.", color = readableOn(c.descriptionForeground, c.sideBarBackground), fontSize = 13.sp)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { license = true }, modifier = Modifier.weight(1f)) {
                Text("License · ${pack.license}", color = c.textLinkForeground, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!preview) TextButton(onClick = { remove = true }, enabled = ready) { Text("Uninstall", color = c.errorForeground) }
        }
    }
    if (remove) AlertDialog(
        onDismissRequest = { remove = false }, title = { Text("Remove ${pack.title}?") },
        text = { Text("Your personal themes and snippets will stay on this device.") },
        confirmButton = { TextButton(onClick = { remove = false; manager.remove(pack) }) { Text("Uninstall") } },
        dismissButton = { TextButton(onClick = { remove = false }) { Text("Cancel") } },
    )
    if (browse) SnippetBrowser(pack, manager, preview) { browse = false }
    if (license) ToolWindow({ license = false }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BarIcon(Icons.Default.Close, "Close license", c.editorForeground, size = 48.dp) { license = false }
            Text(pack.license, color = c.editorForeground, fontWeight = FontWeight.SemiBold)
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { SelectionContainer { Text("${pack.id}  v${pack.release.version}\nSHA-256\n${pack.digest}", color = c.editorForeground) } }
            items(pack.notices.ifBlank { "The package contains no license file. Check the publisher’s terms before use." }.chunked(4000)) {
                SelectionContainer { Text(it, color = c.editorForeground, fontSize = 13.sp) }
            }
        }
    }
}
