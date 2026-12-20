package dev.ferride.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.ExplorerEdit
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.core.FerruxStatus
import dev.ferride.core.FileNode
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.theme.WorkbenchColors
import dev.ferride.workbench.LanguageInfo
import dev.ferride.workbench.Languages
import dev.ferride.workbench.LspServerStatus
import dev.ferride.workbench.SideView
import dev.ferride.workbench.WorkbenchState

/** The Side Bar: one view per Activity Bar entry. */
@Composable
fun SideBar(state: WorkbenchState, modifier: Modifier = Modifier) {
    val c = LocalWorkbenchColors.current
    Column(modifier.background(c.sideBarBackground)) {
        Row(Modifier.fillMaxWidth().height(36.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(state.activeView.title, Modifier.weight(1f))
            if (state.activeView == SideView.SourceControl) ScmTitleActions(state)
        }
        when (state.activeView) {
            SideView.Explorer -> Explorer(state)
            SideView.Search -> SearchView(state)
            SideView.SourceControl -> SourceControlView(state)
            SideView.Languages -> LanguagesView(state)
        }
    }
}

// ----- Explorer ----------------------------------------------------------------

/** Where a row is on screen, for anchoring its long-press menu (not state: no recomposition). */
class CoordsHolder {
    var value: LayoutCoordinates? = null
}

/** A flattened Explorer row: a file/folder, or the inline name box. */
private sealed interface ExplorerRow {
    val key: String

    data class Node(val node: FileNode, val depth: Int) : ExplorerRow {
        override val key get() = node.path
    }

    data class Edit(val edit: ExplorerEdit, val depth: Int) : ExplorerRow {
        override val key get() = "edit:${edit.parent}:${edit.kind}"
    }
}

private fun explorerRows(state: WorkbenchState): List<ExplorerRow> {
    val out = mutableListOf<ExplorerRow>()
    val edit = state.explorerEdit
    fun walk(dir: String, depth: Int) {
        // New items get their name box at the top of their folder, like VS Code.
        if (edit != null && edit.kind != ExplorerEdit.Kind.Rename && edit.parent == dir) out += ExplorerRow.Edit(edit, depth)
        for (node in state.tree[dir].orEmpty()) {
            if (edit?.kind == ExplorerEdit.Kind.Rename && edit.target?.path == node.path) {
                out += ExplorerRow.Edit(edit, depth)
            } else {
                out += ExplorerRow.Node(node, depth)
            }
            if (node.isDir && node.path in state.expanded) walk(node.path, depth + 1)
        }
    }
    walk(state.backend.root, 0)
    return out
}

@Composable
private fun ColumnScope.Explorer(state: WorkbenchState) {
    val c = LocalWorkbenchColors.current
    val haptics = LocalHapticFeedback.current
    val headerCoords = remember { CoordsHolder() }
    // Section header with VS Code's title actions (always visible on touch).
    Row(
        Modifier
            .fillMaxWidth()
            .height(28.dp)
            .onGloballyPositioned { headerCoords.value = it }
            .pointerInput(state.backend.root) {
                detectTapGestures(onLongPress = { at ->
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    val p = headerCoords.value?.localToRoot(at) ?: at
                    state.openExplorerMenu(FileNode(state.backend.name, state.backend.root, "", true, false), p.x, p.y)
                })
            }
            .padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.KeyboardArrowDown, null, tint = c.sideBarForeground, modifier = Modifier.size(16.dp))
        Text(
            state.backend.name.uppercase(),
            color = c.sideBarForeground,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        ExplorerAction(Codicon.NEW_FILE, "New File…") { state.commands.execute(CommandIds.EXPLORER_NEW_FILE) }
        ExplorerAction(Codicon.NEW_FOLDER, "New Folder…") { state.commands.execute(CommandIds.EXPLORER_NEW_FOLDER) }
        ExplorerAction(Codicon.REFRESH, "Refresh Explorer") { state.commands.execute(CommandIds.REFRESH_EXPLORER) }
        ExplorerAction(Codicon.COLLAPSE_ALL, "Collapse Folders in Explorer") { state.commands.execute(CommandIds.COLLAPSE_EXPLORER) }
    }
    val activePath = state.activeTab?.path
    val rows = explorerRows(state)
    val listState = rememberLazyListState()
    val reveal = state.revealRequest
    LaunchedEffect(reveal, rows.size) {
        if (reveal != null) {
            val i = rows.indexOfFirst { it is ExplorerRow.Node && it.node.path == reveal }
            if (i >= 0) {
                listState.animateScrollToItem((i - 3).coerceAtLeast(0))
                state.revealRequest = null
            }
        }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
        items(rows, key = { it.key }) { row ->
            when (row) {
                is ExplorerRow.Node -> TreeRow(state, row.node, row.depth, row.node.path == activePath)
                is ExplorerRow.Edit -> NameBox(state, row.edit, row.depth)
            }
        }
    }
    OutlineSection(state)
}

@Composable
private fun ExplorerAction(glyph: Char, description: String, onClick: () -> Unit) {
    val c = LocalWorkbenchColors.current
    Box(
        Modifier.size(32.dp, 28.dp).clickable(role = Role.Button, onClickLabel = description, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CodiconIcon(glyph, c.sideBarForeground, description = description)
    }
}

@Composable
private fun TreeRow(state: WorkbenchState, node: FileNode, depth: Int, active: Boolean) {
    val c = LocalWorkbenchColors.current
    val haptics = LocalHapticFeedback.current
    val coords = remember { CoordsHolder() }
    fun activate() {
        if (node.isDir) {
            state.toggleDir(node.path)
        } else {
            state.openFile(node.path, preview = true)
            if (!state.sideBarDocked) state.sideBarVisible = false
        }
    }
    val expanded = node.path in state.expanded
    val background = explorerRowSurface(c, active)
    val rowFill by animateColorAsState(
        if (active) c.listActiveSelectionBackground else Color.Transparent,
        animationSpec = Motion.ColorTween,
        label = "explorerRowFill",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .heightIn(min = 32.dp)
            .clip(RoundedCornerShape(6.dp))
            // Only the selection layer is painted here: the side bar already painted its own layer,
            // so repainting a composited colour would stack the translucent layers twice.
            .background(rowFill)
            .onGloballyPositioned { coords.value = it }
            .pointerInput(node.path) {
                detectTapGestures(
                    onTap = { activate() },
                    onLongPress = { at ->
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val p = coords.value?.localToRoot(at) ?: at
                        state.openExplorerMenu(node, p.x, p.y)
                    },
                )
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                // The tap above is a raw pointer gesture, which TalkBack can't trigger: expose it as the
                // click action, and say whether a folder is open.
                onClick(label = if (node.isDir) "Toggle folder" else "Open file") {
                    activate()
                    true
                }
                if (node.isDir) stateDescription = if (expanded) "Expanded" else "Collapsed"
                // TalkBack's long-press action opens the same menu at the row.
                onLongClick(label = "Show actions") {
                    val box = coords.value ?: return@onLongClick false
                    val p = box.localToRoot(Offset(box.size.width / 2f, box.size.height / 2f))
                    state.openExplorerMenu(node, p.x, p.y)
                    true
                }
            }
            .padding(start = (6 + depth * 12).dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(node.isDir, expanded, node.name, background)
        Text(
            node.name,
            color = if (node.isHidden) c.descriptionForeground else c.sideBarForeground,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The opaque colour an Explorer row actually renders on (chrome, then side bar, then the selection layer). */
internal fun explorerRowSurface(colors: WorkbenchColors, selected: Boolean): Color =
    if (selected) colors.listActiveSelectionBackground.compositeOver(colors.sideBarSurface()) else colors.sideBarSurface()

@Composable
private fun RowIcon(isDir: Boolean, expanded: Boolean, name: String, background: Color) {
    val c = LocalWorkbenchColors.current
    if (isDir) {
        Icon(
            if (expanded) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            null,
            tint = c.sideBarForeground,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
    } else {
        Spacer(Modifier.width(4.dp))
        FileIcon(name, background = background)
        Spacer(Modifier.width(4.dp))
    }
}

/**
 * VS Code's inline name box in the tree: Enter applies, Back/Esc cancels;
 * leaving it applies a valid name and cancels otherwise. Validation messages
 * show under it in `inputValidation.*` colors.
 */
@Composable
private fun NameBox(state: WorkbenchState, edit: ExplorerEdit, depth: Int) {
    val c = LocalWorkbenchColors.current
    val focus = remember { FocusRequester() }
    var value by remember(edit) {
        // Renaming selects the name without its extension, like VS Code.
        val name = edit.initial
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        mutableStateOf(TextFieldValue(name, TextRange(0, dot)))
    }
    val error = if (value.text.isEmpty() && edit.kind != ExplorerEdit.Kind.Rename) null else state.validateName(edit, value.text)
    var hadFocus by remember(edit) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = (8 + depth * 12).dp, end = 8.dp, top = 2.dp, bottom = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val isDir = edit.kind == ExplorerEdit.Kind.NewFolder || edit.target?.isDir == true
            RowIcon(isDir, false, value.text.ifEmpty { "file" }, c.sideBarSurface())
            BasicTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                textStyle = TextStyle(color = c.inputForeground, fontSize = 13.sp),
                cursorBrush = SolidColor(c.editorCursor),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onDone = { state.commitExplorerEdit(value.text) }),
                modifier = Modifier
                    .weight(1f)
                    .height(26.dp)
                    .background(c.inputBackground)
                    .border(1.dp, if (error != null) c.inputValidationErrorBorder else c.focusBorder)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
                    .focusRequester(focus)
                    .reportsTextInputFocus()
                    .onFocusChanged { f ->
                        if (f.isFocused) {
                            hadFocus = true
                        } else if (hadFocus && state.explorerEdit == edit) {
                            if (value.text.isNotBlank() && state.validateName(edit, value.text) == null) {
                                state.commitExplorerEdit(value.text)
                            } else {
                                state.cancelExplorerEdit()
                            }
                        }
                    }
                    .testTag("explorer-name-box"),
            )
        }
        if (error != null) {
            Text(
                markdownBold(error),
                color = c.inputForeground,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier
                    .padding(start = 24.dp)
                    .fillMaxWidth()
                    .background(c.inputValidationErrorBackground)
                    .border(1.dp, c.inputValidationErrorBorder)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
        }
    }
    LaunchedEffect(edit) { runCatching { focus.requestFocus() } }
    BackHandler { state.cancelExplorerEdit() }
}

/** `**bold**` spans, as VS Code's validation messages use them. */
private fun markdownBold(text: String): AnnotatedString = buildAnnotatedString {
    text.split("**").forEachIndexed { i, part ->
        if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part) } else append(part)
    }
}

// ----- Search ------------------------------------------------------------------

@Composable
private fun SearchView(state: WorkbenchState) {
    if (!state.backend.supportsTextSearch) {
        CopyIntoProjectsWelcome(state, "Text search")
        return
    }
    val c = LocalWorkbenchColors.current
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().height(32.dp)
                .background(c.inputBackground, RoundedCornerShape(3.dp))
                .border(1.dp, c.inputBorder, RoundedCornerShape(3.dp))
                .padding(start = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (state.searchQuery.isEmpty()) Text("Search", color = c.descriptionForeground, fontSize = 13.sp)
                BasicTextField(
                    value = state.searchQuery,
                    onValueChange = { state.searchQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(color = c.inputForeground, fontSize = 13.sp),
                    cursorBrush = SolidColor(c.editorCursor),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { state.runSearch() }),
                    modifier = Modifier.fillMaxWidth().reportsTextInputFocus().semantics { contentDescription = "Search" },
                )
            }
            Toggle("Aa", "Match Case", state.searchCaseSensitive) { state.searchCaseSensitive = it; state.runSearch() }
            Toggle("ab", "Match Whole Word", state.searchWholeWord) { state.searchWholeWord = it; state.runSearch() }
            Toggle(".*", "Use Regular Expression", state.searchRegex) { state.searchRegex = it; state.runSearch() }
        }
        Spacer(Modifier.height(6.dp))
        // One state at a time: a running search hides the previous query's matches, and an error shows no matches.
        val error = state.searchError
        val result = state.searchResult
        if (state.searching) {
            Text("Searching…", color = c.descriptionForeground, fontSize = 12.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        } else if (error != null) {
            Text(error, color = c.errorForeground, fontSize = 12.sp)
        } else if (result != null) {
            val files = result.hits.groupBy { it.relPath }
            Text(
                searchSummary(result.hits.size, files.size, result.truncated),
                color = c.descriptionForeground,
                fontSize = 12.sp,
            )
            LazyColumn(Modifier.fillMaxSize()) {
                files.forEach { (rel, hits) ->
                    item(key = "f:$rel") {
                        Row(Modifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically) {
                            FileIcon(rel.substringAfterLast('/'), background = c.sideBarSurface())
                            Spacer(Modifier.width(4.dp))
                            // The name and the folder path share the row: when both fit they keep their natural width, and
                            // otherwise the shorter one keeps what it needs and the longer one gets the rest (never less than
                            // half), so an empty or short folder gives its width back to the file name. Both are ellipsized
                            // and the count badge keeps the end of the row.
                            val folder = rel.substringBeforeLast('/', "")
                            NameAndFolder(Modifier.weight(1f)) {
                                Text(
                                    rel.substringAfterLast('/'),
                                    color = c.sideBarForeground,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (folder.isNotEmpty()) {
                                    Text(
                                        folder,
                                        color = c.descriptionForeground,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            CountBadge(hits.size)
                        }
                    }
                    items(hits, key = { "h:${it.relPath}:${it.line}" }) { hit ->
                        val text = buildAnnotatedString {
                            val t = hit.lineText.trimStart()
                            val cut = hit.lineText.length - t.length
                            append(t)
                            hit.ranges.forEach { r ->
                                val a = (r.start - cut).coerceIn(0, t.length)
                                val b = (r.end - cut).coerceIn(a, t.length)
                                addStyle(SpanStyle(background = c.editorSelection, color = c.editorForeground), a, b)
                            }
                        }
                        Text(
                            text,
                            color = c.sideBarForeground,
                            fontSize = 12.sp,
                            fontFamily = JetBrainsMonoFontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { state.openFile(hit.path, preview = true, line = hit.line)
                                    if (!state.sideBarDocked) state.sideBarVisible = false }
                                .padding(start = 20.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Toggle(label: String, description: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalWorkbenchColors.current
    Box(
        // The whole 28 dp slot is the target and the semantics node; only the painted chip is inset by 2 dp.
        Modifier.size(28.dp)
            .clickable(onClickLabel = description, role = Role.Switch) { onChange(!on) }
            .semantics { contentDescription = description; stateDescription = if (on) "On" else "Off" }
            .padding(2.dp)
            .background(if (on) c.listActiveSelectionBackground else c.inputBackground, RoundedCornerShape(3.dp))
            .border(1.dp, if (on) c.focusBorder else c.inputBackground, RoundedCornerShape(3.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = c.inputForeground, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}

// ----- Languages (the Extensions equivalent) ----------------------------------------

@Composable
private fun LanguagesView(state: WorkbenchState) {
    val c = LocalWorkbenchColors.current
    var configuring by remember { mutableStateOf<LanguageInfo?>(null) }
    configuring?.let { lang -> LanguageServerSheet(state, lang) { configuring = null } }
    state.lsp.lspRevision // observe server status transitions
    val ferruxReady = state.ferrux is FerruxStatus.Ready
    val activeLang = state.activeTab?.model?.takeIf { !it.isClosed }?.language
    val languages = remember(activeLang) {
        Languages.all.sortedBy { if (it.id == activeLang) 0 else 1 }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                "Browse Extensions", color = c.textLinkForeground, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { state.extensions.open() }.padding(14.dp),
            )
        }
        items(languages, key = { it.id }) { lang ->
            val spec = state.lsp.serverSpecFor(lang.id)
            val status = state.lsp.statusForLanguage(lang.id)
            val serverName = spec?.displayName ?: lang.server
            Row(
                Modifier.fillMaxWidth().testTag("language-row-${lang.id}").padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(36.dp).testTag("language-badge").background(c.inputBackground, RoundedCornerShape(4.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    FileIcon(lang.iconFile, background = c.inputBackground.compositeOver(c.sideBarSurface()))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(lang.name, color = c.sideBarForeground, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    val (statusText, statusColor) = when {
                        !state.settings.lspEnabled -> "Language server: $serverName (disabled)" to c.descriptionForeground
                        !ferruxReady -> "Language server: $serverName — requires Ferrux" to c.descriptionForeground
                        spec == null -> "Language server: none" to c.descriptionForeground
                        else -> when (status) {
                            LspServerStatus.Stopped -> "Language server: $serverName (idle)" to c.descriptionForeground
                            LspServerStatus.Starting -> "Language server: $serverName (starting…)" to c.focusBorder
                            is LspServerStatus.Ready -> "Language server: ${status.serverName} (ready)" to c.sideBarForeground
                            is LspServerStatus.Unavailable -> "$serverName (unavailable)" to c.errorForeground
                        }
                    }
                    Text(statusText, color = statusColor, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(
                        "Configure", color = c.textLinkForeground, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable(role = Role.Button) { configuring = lang }
                            .testTag("configure-server-${lang.id}").padding(vertical = 8.dp),
                    )
                }
                if (ferruxReady && state.settings.lspEnabled && spec != null) {
                    if (status is LspServerStatus.Ready || status is LspServerStatus.Starting) {
                        Text(
                            "Stop",
                            color = c.descriptionForeground,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .clickable(role = Role.Button) { state.lsp.stopLanguage(lang.id) }
                                .padding(horizontal = 8.dp, vertical = 14.dp),
                        )
                    }
                    Text(
                        if (status is LspServerStatus.Ready || status is LspServerStatus.Starting) "Restart" else "Start",
                        color = c.textLinkForeground,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clickable(role = Role.Button) { state.lsp.restartLanguage(lang.id, state.allTabs) }
                            .padding(horizontal = 8.dp, vertical = 14.dp),
                    )
                }
            }
        }
    }
}

/**
 * VS Code-style "view welcome" for folders opened with the system picker
 * (SAF): no real path, so ripgrep and Git can't run. Says so plainly and
 * offers the fix instead of pretending.
 */
@Composable
fun CopyIntoProjectsWelcome(state: WorkbenchState, feature: String) {
    val c = LocalWorkbenchColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(
            "$feature isn't available for folders opened with the system file picker: Android only lets " +
                "Ferride read them one file at a time.",
            color = c.sideBarForeground,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Copy this folder into Ferride projects to enable Git and fast search. The original stays where it is.",
            color = c.descriptionForeground,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        Spacer(Modifier.height(14.dp))
        val busy = state.copyProgress
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .background(c.buttonBackground.copy(alpha = if (busy == null) 1f else 0.6f), RoundedCornerShape(2.dp))
                .clickable(enabled = busy == null, role = androidx.compose.ui.semantics.Role.Button) {
                    state.commands.execute(dev.ferride.workbench.CommandIds.COPY_INTO_PROJECTS)
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(busy ?: "Copy into Ferride Projects", color = c.buttonForeground, fontSize = 13.sp, maxLines = 1)
        }
    }
}

/** "1 result in 1 file", "3 results in 2 files" (+ a note when the search stopped at its limit). */
internal fun searchSummary(hits: Int, files: Int, truncated: Boolean): String {
    val results = if (hits == 1) "1 result" else "$hits results"
    val inFiles = if (files == 1) "1 file" else "$files files"
    return "$results in $inFiles" + if (truncated) " (truncated)" else ""
}

/**
 * A file name followed by its (optional) folder on one line. Natural widths when both fit; otherwise the
 * shorter keeps what it needs and the longer takes the rest, down to half of the line. A single child (no
 * folder) may use the whole line.
 */
@Composable
private fun NameAndFolder(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val gap = 6.dp.roundToPx()
        val name = measurables.first()
        val folder = measurables.getOrNull(1)
        val room = constraints.maxWidth
        val nameWant = name.maxIntrinsicWidth(Int.MAX_VALUE)
        val folderWant = folder?.maxIntrinsicWidth(Int.MAX_VALUE) ?: 0
        val avail = if (folder != null) (room - gap).coerceAtLeast(0) else room
        val half = avail / 2
        val nameWidth = when {
            folder == null -> minOf(nameWant, avail)
            nameWant + folderWant <= avail -> nameWant
            nameWant <= half -> nameWant
            folderWant <= half -> avail - folderWant
            else -> avail - half
        }
        val folderWidth = if (folder == null) 0 else minOf(folderWant, avail - nameWidth)
        val namePlaceable = name.measure(Constraints(maxWidth = nameWidth))
        val folderPlaceable = folder?.measure(Constraints(maxWidth = folderWidth))
        val height = maxOf(namePlaceable.height, folderPlaceable?.height ?: 0)
        val width = namePlaceable.width + (folderPlaceable?.let { gap + it.width } ?: 0)
        layout(width, height) {
            namePlaceable.placeRelative(0, (height - namePlaceable.height) / 2)
            folderPlaceable?.placeRelative(namePlaceable.width + gap, (height - folderPlaceable.height) / 2)
        }
    }
}
