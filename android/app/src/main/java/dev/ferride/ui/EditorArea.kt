package dev.ferride.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.EditorModel
import dev.ferride.editor.SelectionUi
import dev.ferride.editor.Squiggle
import dev.ferride.scm.GitCommandIds
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.rangeIn
import dev.ferride.workbench.CompletionEntry
import dev.ferride.workbench.CompletionPopupState
import dev.ferride.workbench.EditorGroup
import dev.ferride.workbench.EditorTab
import dev.ferride.workbench.HoverPopupState
import dev.ferride.workbench.replySections
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import kotlin.math.roundToInt

/**
 * The editor area: one or two editor groups side by side (View: Split
 * Editor). Each group has its own tabs, breadcrumbs and editor. Compact
 * windows show only the active group.
 */
@Composable
fun EditorArea(state: WorkbenchState, modifier: Modifier = Modifier, focusMode: Boolean = false) {
    val c = LocalWorkbenchColors.current
    val visible = if (state.compactWindow) listOf(state.activeGroup) else state.groups.toList()
    Row(modifier.fillMaxWidth().background(c.editorBackground)) {
        visible.forEachIndexed { i, group ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(c.tabBorder))
            key(group) {
                // Two groups are told apart by name for screen readers.
                val named = if (visible.size > 1) Modifier.semantics { paneTitle = "Editor group ${i + 1}" } else Modifier
                EditorGroupView(state, group, Modifier.weight(1f).fillMaxHeight().then(named), focusMode)
            }
        }
    }
}

@Composable
private fun EditorGroupView(state: WorkbenchState, group: EditorGroup, modifier: Modifier, focusMode: Boolean) {
    val c = LocalWorkbenchColors.current
    Column(modifier) {
        val tab = group.activeTab
        if (!focusMode && group.tabs.isNotEmpty()) TabStrip(state, group)
        val model = tab?.model?.takeIf { !it.isClosed }
        when {
            tab == null -> {
                Welcome(state, Modifier.weight(1f))
                SideEffect { state.disposeRetired(null, group) }
            }
            tab.kind == TabKind.Settings -> {
                SettingsEditor(state, Modifier.weight(1f))
                SideEffect { state.disposeRetired(null, group) }
            }
            tab.kind == TabKind.Welcome -> {
                WelcomePage(state, Modifier.weight(1f))
                SideEffect { state.disposeRetired(null, group) }
            }
            tab.kind == TabKind.MarkdownPreview -> {
                MarkdownPreview(state, state.previewSourcePath(tab), Modifier.weight(1f))
                SideEffect { state.disposeRetired(null, group) }
            }
            model != null -> {
                if (!focusMode) Breadcrumbs(state, group, tab)
                // Open Preview to the Side: the rendered file next to its editor on wide windows.
                // The editor stays at one call site in every layout, so opening or
                // closing the preview keeps the same view (and its scroll position).
                // With two editor groups the preview opens as a tab in the other group instead.
                Row(Modifier.weight(1f)) {
                    CodeEditor(state, group, tab, model, Modifier.weight(1f).fillMaxHeight())
                    if (state.sideBarDocked && state.groups.size == 1 && state.sidePreview == tab.path) {
                        Box(Modifier.width(1.dp).fillMaxHeight().background(c.panelBorder))
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            SidePreviewHeader(state, tab)
                            MarkdownPreview(state, tab.path, Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

/** The docked preview's title: its own name, and a button that closes it. */
@Composable
private fun SidePreviewHeader(state: WorkbenchState, source: EditorTab) {
    val c = LocalWorkbenchColors.current
    Row(
        Modifier.fillMaxWidth().height(38.dp).background(c.editorGroupHeaderBackground).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CodiconIcon(Codicon.PREVIEW, c.tabActiveForeground)
        Text(
            "Preview ${source.name}",
            color = c.tabActiveForeground,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 6.dp),
        )
        BarIcon(Icons.Filled.Close, "Close Preview to the Side", c.tabActiveForeground, size = 38.dp, iconSize = 16.dp) {
            state.sidePreview = null
        }
    }
}

@Composable
private fun CodeEditor(state: WorkbenchState, group: EditorGroup, tab: EditorTab, model: EditorModel, modifier: Modifier) {
    val c = LocalWorkbenchColors.current
    tab.revision // re-read decorations after edits
    val focusedGroup = group === state.activeGroup
    val matches = if (focusedGroup) state.findMatchesInActive() else emptyList()
    val squiggles = state.diagnostics[tab.path].orEmpty().map { d ->
        Squiggle(model.offsetAt(d.line, d.startColumn), model.offsetAt(d.endLine, d.endColumn), d.severity)
    }
    // Sticky scroll follows the outline of this editor's own document (the other group may show another file).
    val stickyScopes = if (state.settings.stickyScroll) {
        state.symbolsFor(model).filter { it.endLine > it.startLine }.map { it.startLine..it.endLine }
    } else {
        emptyList()
    }
    var selectionUi by remember { mutableStateOf<SelectionUi?>(null) }
    val viewRef = remember { arrayOfNulls<CodeEditorView>(1) }
    val problem = tab.pendingProblem
    val line = tab.pendingLine
    val position = tab.pendingReturn
    LaunchedEffect(tab, problem, line, position, focusedGroup) {
        if (!focusedGroup || state.activeTab !== tab || model.isClosed) return@LaunchedEffect
        val view = viewRef[0]?.takeIf { it.model === model } ?: return@LaunchedEffect
        when {
            problem != null -> {
                tab.pendingProblem = null
                val range = problem.rangeIn(model)
                view.select(range.start, range.end)
                state.problemReview = tab to problem
            }
            position != null -> {
                tab.pendingReturn = null
                if (position.tab.model === model && position.version == model.version) {
                    view.returnToEdit(position.cursors, position.anchor)
                }
            }
            line != null -> {
                tab.pendingLine = null
                view.goToLine(line)
            }
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // The defaults follow this editor's own width, not the window's: half a wide window is a narrow pane.
        val paneWidth = maxWidth.value
        SideEffect { group.paneWidthDp = paneWidth }
        val style = editorStyle(c, state.settings, state.wordWrapFor(paneWidth), state.minimapFor(paneWidth))
        AndroidView(
            factory = { ctx ->
                CodeEditorView(ctx).also {
                    // An editor of the other group is never focusable, not even before its first update.
                    it.takesKeyboard = group === state.activeGroup
                    // Scroll positions live in the workbench (one set per group), so they outlive this view.
                    it.anchors = group.scrollAnchors
                    viewRef[0] = it
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = { view ->
                view.style = style
                // Switch to the new model first, then free closed ones (never the reverse).
                view.setModel(model)
                state.disposeRetired(model, group)
                // Edits from the other group's view of the same file redraw this one too.
                view.invalidate()
                view.onChange = { changed -> state.onEditorChanged(tab, changed) }
                view.onSyntaxUpdated = { tab.revision++ }
                view.onSnippetStop = { start, end, choices -> state.onSnippetStop(tab, start, end, choices) }
                view.onSnippetEnded = { reason -> state.message = reason }
                view.onInterceptKeyDown = { keyCode, event -> state.onEditorKeyDown(keyCode, event) }
                // Focus never moves the group: a user's action on this view does, before it takes the keyboard.
                view.onActivate = { state.focusGroup(state.groups.indexOf(group)) }
                view.onFocus = { focused ->
                    if (group.editor === view) {
                        val holds = focused && group === state.activeGroup
                        state.editorFocused = holds
                        if (holds) state.forgetOwedKeyboard()
                    }
                }
                // The Explorer context menu is modal: the focused native editor must not take keyboard input behind it.
                view.inputInert = state.contextMenu != null
                view.findMatches = matches
                view.currentMatch = if (focusedGroup) state.find.current else -1
                view.squiggles = squiggles
                view.stickyScrollEnabled = state.settings.stickyScroll
                view.stickyScopes = stickyScopes
                view.accessibilityLabel = "${tab.name}, editor"
                view.onSelectionUi = { selectionUi = it }
                group.editor = view
                // Read the focused group here, not from a value captured at composition: a change of
                // state this block reads runs it again before the recomposition that replaces it.
                // Typing must never edit the unfocused group's file: only the focused group's editor is focusable.
                view.takesKeyboard = group === state.activeGroup && group.showsEditor
                if (group === state.activeGroup) {
                    // The focused group's editor owns the document's selection (Status Bar, LSP, Find read it),
                    // and takes the keyboard when it is owed it.
                    view.claimSelection()
                    if (state.editorFocusPending) {
                        // Posted: a view only now being attached (a split, an editor after a page) cannot keep the
                        // focus yet. Still owed when it runs: no input, page or group change took over meanwhile.
                        view.post {
                            if (state.editorFocusPending && view.takesKeyboard &&
                                group === state.activeGroup && group.editor === view
                            ) {
                                state.editorFocusPending = false
                                // A view that already holds focus receives no second focus callback.
                                if (view.requestFocus() && view.hasFocus()) {
                                    state.editorFocused = true
                                    state.forgetOwedKeyboard()
                                }
                            }
                        }
                    }
                }
            },
            onRelease = { view ->
                view.onSyntaxUpdated = null
                view.onInterceptKeyDown = null
                view.onSnippetStop = null
                view.onSnippetEnded = null
                view.onSelectionUi = null
                view.onActivate = null
                selectionUi = null
                if (viewRef[0] === view) viewRef[0] = null
                view.onFocus = null
                // A released view must not clear the focus of its replacement.
                if (group.editor === view) {
                    group.editor = null
                    if (group === state.activeGroup) state.editorFocused = false
                }
                view.setModel(null)
                state.disposeRetired(null, group)
            },
        )
        AnimatedVisibility(
            visible = state.find.visible && focusedGroup,
            enter = Motion.SlideDownEnter,
            exit = Motion.SlideUpExit,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 14.dp),
        ) {
            FindWidget(state, matches.size, maxWidth)
        }
        if (state.find.visible && focusedGroup) {
            // Back closes the Find widget first (registered before the selection and popup handlers
            // below, which therefore still win); without it Back left the app with Find open.
            BackHandler { state.closeFind() }
        }
        selectionUi?.let { ui ->
            SelectionToolbar(
                ui, onAction = { viewRef[0]?.onSelectionToolbarAction(it) },
                onExplain = if (tab.kind == TabKind.File) ({
                    state.focusGroup(state.groups.indexOf(group))
                    state.commands.execute(CommandIds.EXPLAIN_SELECTION)
                }) else null,
            )
            BackHandler { viewRef[0]?.hideSelectionControls() }
        }
        val completion = state.lsp.completionPopup?.takeIf { it.path == tab.path && focusedGroup }
        if (completion != null) {
            val anchor = viewRef[0]?.caretPopupAnchor(completion.anchorOffset) ?: (0f to 48f)
            val linePx = viewRef[0]?.textLineHeightPx ?: 48f
            CompletionPopup(
                popup = completion,
                anchorPx = anchor,
                lineHeightPx = linePx,
                maxContainerWidth = maxWidth,
                maxContainerHeight = maxHeight,
                onSelect = { item -> state.lsp.acceptCompletion(item) },
                onDismiss = { state.lsp.dismissCompletion() },
            )
            BackHandler { state.lsp.dismissCompletion() }
        } else {
            val hover = state.lsp.hoverPopup?.takeIf { it.path == tab.path && focusedGroup }
            if (hover != null) {
                val anchor = viewRef[0]?.caretPopupAnchor(hover.offset) ?: (0f to 48f)
                val linePx = viewRef[0]?.textLineHeightPx ?: 48f
                HoverCard(
                    state = state,
                    hover = hover,
                    anchorPx = anchor,
                    lineHeightPx = linePx,
                    maxContainerWidth = maxWidth,
                    maxContainerHeight = maxHeight,
                    onDismiss = { state.lsp.dismissHover() },
                )
                BackHandler { state.lsp.dismissHover() }
            }
        }
        if (focusedGroup) state.lsp.navigationProgress?.let { title ->
            val colors = LocalWorkbenchColors.current
            Row(
                Modifier.align(Alignment.BottomCenter).padding(8.dp)
                    .shadow(5.dp, RoundedCornerShape(8.dp))
                    .background(colors.menuBackground, RoundedCornerShape(8.dp))
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, color = colors.menuForeground, fontSize = 13.sp, modifier = Modifier.weight(1f, false))
                androidx.compose.material3.TextButton(onClick = state.lsp::cancelNavigation) {
                    Text("Cancel", color = readableOn(colors.textLinkForeground, colors.menuBackground))
                }
            }
            BackHandler { state.lsp.cancelNavigation() }
        }
    }
}

@Composable
internal fun TabStrip(state: WorkbenchState, group: EditorGroup, modifier: Modifier = Modifier, maxTabWidth: Dp = 240.dp) {
    val c = LocalWorkbenchColors.current
    val listState = rememberLazyListState()
    LaunchedEffect(group.activeIndex) {
        if (group.activeIndex >= 0) listState.animateScrollToItem(group.activeIndex)
    }
    val tab = group.activeTab
    val focusedGroup = group === state.activeGroup
    Row(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .background(c.editorGroupHeaderBackground)
            .drawBehind {
                val h = 1.dp.toPx()
                drawRect(c.tabBorder, topLeft = Offset(0f, size.height - h), size = Size(size.width, h))
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LazyRow(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .drawWithContent {
                    drawContent()
                    val fadeW = 16.dp.toPx()
                    if (listState.canScrollForward) {
                        drawRect(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, c.editorGroupHeaderBackground),
                                startX = size.width - fadeW,
                                endX = size.width,
                            ),
                            topLeft = Offset(size.width - fadeW, 0f),
                            size = Size(fadeW, size.height - 1.dp.toPx()),
                        )
                    }
                },
        ) {
            // Two tabs of one path (merged copies that both hold unsaved edits) still need distinct keys.
            itemsIndexed(group.tabs, key = { i, t -> if (group.tabs.count { it.path == t.path } > 1) "${t.path}#$i" else t.path }) { index, t ->
                EditorTabItem(
                    t,
                    active = index == group.activeIndex,
                    focusedGroup = focusedGroup,
                    maxWidth = maxTabWidth,
                    onSelect = { state.selectTab(index, group) },
                ) {
                    state.requestCloseTab(index, group)
                }
            }
        }
        // Editor title actions (VS Code shows these at the right of the tab bar).
        // Markdown files get VS Code's "Open Preview to the Side" title action.
        if (tab.hasMarkdownPreview()) {
            PreviewTitleAction(state, group, c.tabActiveForeground, 38.dp)
        }
        if (state.canSplit && tab != null) {
            Box(
                Modifier.size(38.dp).clickable(role = Role.Button, onClickLabel = "Split Editor Right") {
                    state.focusGroup(state.groups.indexOf(group))
                    state.commands.execute(CommandIds.SPLIT_EDITOR)
                },
                contentAlignment = Alignment.Center,
            ) {
                CodiconIcon(Codicon.SPLIT_HORIZONTAL, c.tabActiveForeground, description = "Split Editor Right")
            }
        }
        if (tab?.kind == TabKind.Settings) {
            BarIcon(Icons.Outlined.DataObject, "Open Settings (JSON)", c.tabActiveForeground, size = 38.dp, iconSize = 18.dp) {
                // The JSON opens next to the Settings page that asked for it, in this group.
                state.focusGroup(state.groups.indexOf(group))
                state.commands.execute(CommandIds.OPEN_SETTINGS_JSON)
            }
        }
    }
}

internal fun EditorTab?.hasMarkdownPreview(): Boolean =
    this?.kind == TabKind.File && model?.takeIf { !it.isClosed }?.language == "markdown"

@Composable
internal fun PreviewTitleAction(state: WorkbenchState, group: EditorGroup, tint: Color, size: Dp) {
    val tab = group.activeTab ?: return
    val label = if (state.sideBarDocked && state.groups.size == 1 && state.sidePreview == tab.path) {
        "Close Preview to the Side"
    } else {
        "Open Preview to the Side"
    }
    Box(
        Modifier.size(size).clickable(role = Role.Button, onClickLabel = label) {
            state.focusGroup(state.groups.indexOf(group))
            state.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE)
        },
        contentAlignment = Alignment.Center,
    ) {
        CodiconIcon(Codicon.OPEN_PREVIEW, tint, description = label)
    }
}

@Composable
private fun EditorTabItem(
    tab: EditorTab,
    active: Boolean,
    focusedGroup: Boolean,
    maxWidth: Dp,
    onSelect: () -> Unit,
    onClose: () -> Unit,
) {
    val c = LocalWorkbenchColors.current
    // The active tab of an unfocused group has no accent border. Its text is not dimmed
    // (VS Code's tab.unfocused* alpha falls below the 4.5:1 text contrast floor on light themes).
    val bg by animateColorAsState(
        if (active) c.tabActiveBackground else c.tabInactiveBackground,
        animationSpec = Motion.ColorTween,
        label = "tabBg",
    )
    val fg by animateColorAsState(
        if (active) c.tabActiveForeground else c.tabInactiveForeground,
        animationSpec = Motion.ColorTween,
        label = "tabFg",
    )
    val closeInteraction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxHeight()
            .widthIn(max = maxWidth)
            .background(bg)
            .semantics { selected = active }
            .clickable(role = Role.Tab, onClick = {
                if (active) tab.preview = false
                onSelect()
            }),
    ) {
        Row(Modifier.fillMaxHeight().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (tab.kind == TabKind.Settings) {
                Icon(Icons.Outlined.Settings, null, tint = fg, modifier = Modifier.size(16.dp))
            } else if (tab.kind == TabKind.Welcome) {
                CodiconIcon(Codicon.ROCKET, fg)
            } else if (tab.kind == TabKind.MarkdownPreview) {
                CodiconIcon(Codicon.PREVIEW, fg)
            } else {
                FileIcon(
                    tab.name,
                    background = (if (active) c.tabActiveBackground else c.tabInactiveBackground)
                        .compositeOver(c.editorGroupHeaderBackground.compositeOver(c.editorContentSurface())),
                )
            }
            Spacer(Modifier.width(5.dp))
            Text(
                tab.name,
                color = fg,
                fontSize = 13.sp,
                fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                fontStyle = if (tab.preview) FontStyle.Italic else FontStyle.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(2.dp))
            Box(
                Modifier
                    .size(32.dp)
                    .tactilePressSurface(closeInteraction, c.listHoverBackground, cornerRadius = 6.dp)
                    .clickable(
                        interactionSource = closeInteraction,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "Close ${tab.name}",
                        onClick = onClose,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (tab.dirty) {
                    // A dot alone says nothing to a screen reader.
                    Box(Modifier.size(8.dp).background(fg, CircleShape).semantics { contentDescription = "Unsaved changes" })
                } else {
                    Icon(Icons.Default.Close, "Close", tint = fg, modifier = Modifier.size(14.dp))
                }
            }
        }
        // Decoration follows the measured content. It must not make a short tab grow to the cap.
        Box(Modifier.matchParentSize().drawBehind {
            if (active && focusedGroup) {
                drawRoundRect(
                    c.tabActiveBorderTop,
                    size = Size(size.width, 2.5.dp.toPx()),
                    cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
                )
            }
            val borderWidth = 1.dp.toPx()
            drawRect(
                c.tabBorder.copy(alpha = c.tabBorder.alpha * 0.7f),
                topLeft = Offset(size.width - borderWidth, 6.dp.toPx()),
                size = Size(borderWidth, (size.height - 12.dp.toPx()).coerceAtLeast(0f)),
            )
        })
    }
}

@Composable
private fun Breadcrumbs(state: WorkbenchState, group: EditorGroup, tab: EditorTab) {
    val c = LocalWorkbenchColors.current
    tab.revision // follow the caret
    val parts = when (tab.kind) {
        TabKind.SettingsJson -> listOf("User", "settings.json")
        else -> listOf(state.backend.name) + tab.path.removePrefix(state.backend.root).trimStart('/').split('/')
    }
    // VS Code's symbol segments: the symbols enclosing the caret, outermost first.
    val symbols = if (tab.kind == TabKind.File) state.symbolsFor(tab.model) else emptyList()
    // This group's own caret: a file split in two has one caret per editor.
    val caret = (group.editor as? CodeEditorView)?.shownSelection()?.head
        ?: tab.model?.takeIf { !it.isClosed }?.selection?.head ?: -1
    val chain = state.symbolChainAt(symbols, caret)
    val scroll = rememberScrollState()
    LaunchedEffect(chain, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(
        Modifier.fillMaxWidth().height(24.dp).horizontalScroll(scroll).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        parts.forEachIndexed { i, p ->
            if (i == parts.lastIndex) FileIcon(p, background = c.editorContentSurface())
            Text(p, color = c.breadcrumbForeground, fontSize = 12.sp, maxLines = 1, softWrap = false)
            if (i < parts.lastIndex || chain.isNotEmpty()) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = c.breadcrumbForeground, modifier = Modifier.size(14.dp))
            }
        }
        chain.forEachIndexed { k, i ->
            val s = symbols[i]
            Row(
                Modifier.clickable(onClickLabel = "Go to ${s.name}") { state.revealSymbol(s, group) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CodiconIcon(SymbolIcons.glyph(s.kind), SymbolIcons.color(s.kind, c.isDark, c.breadcrumbForeground), size = 14.dp)
                Spacer(Modifier.width(3.dp))
                Text(s.name, color = c.breadcrumbForeground, fontSize = 12.sp, maxLines = 1, softWrap = false)
            }
            if (k < chain.lastIndex) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = c.breadcrumbForeground, modifier = Modifier.size(14.dp))
            }
        }
    }
}

@Composable
private fun Welcome(state: WorkbenchState, modifier: Modifier) {
    val c = LocalWorkbenchColors.current
    // Scrolls: in landscape or at a large font scale the five links no longer fit above the status bar.
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Ferride", color = c.editorForeground, fontSize = 34.sp, fontWeight = FontWeight.Light)
        Text("A code editor for your phone", color = c.descriptionForeground, fontSize = 16.sp)
        Spacer(Modifier.height(28.dp))
        Text("Start", color = c.editorForeground, fontSize = 17.sp)
        Spacer(Modifier.height(8.dp))
        listOf(
            "Go to File…" to CommandIds.QUICK_OPEN,
            "Show All Commands" to CommandIds.SHOW_COMMANDS,
            "Open Explorer" to CommandIds.VIEW_EXPLORER,
            "Clone Git Repository…" to GitCommandIds.CLONE,
            "Open Settings" to CommandIds.OPEN_SETTINGS,
        ).forEach { (label, id) ->
            val key = state.commands.get(id)?.keybinding
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { state.commands.execute(id) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, color = c.focusBorder, fontSize = 14.sp, modifier = Modifier.weight(1f))
                if (key != null) KeybindingLabel(key)
            }
        }
    }
}

@Composable
private fun CompletionPopup(
    popup: CompletionPopupState,
    anchorPx: Pair<Float, Float>,
    lineHeightPx: Float,
    maxContainerWidth: Dp,
    maxContainerHeight: Dp,
    onSelect: (CompletionEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalWorkbenchColors.current
    val density = LocalDensity.current
    val filtered = popup.filteredItems
    val popupWidthDp = minOf(maxContainerWidth - 16.dp, 320.dp).coerceAtLeast(160.dp)
    val maxHeightDp = minOf(maxContainerHeight - 16.dp, 220.dp).coerceAtLeast(80.dp)

    val containerW = with(density) { maxContainerWidth.toPx() }
    val containerH = with(density) { maxContainerHeight.toPx() }
    val popupW = with(density) { popupWidthDp.toPx() }
    val maxPopupH = with(density) { maxHeightDp.toPx() }
    val marginPx = with(density) { 8.dp.toPx() }

    val xPx = anchorPx.first.coerceIn(marginPx, (containerW - popupW - marginPx).coerceAtLeast(marginPx))
    val belowY = anchorPx.second
    val yPx = if (belowY + maxPopupH <= containerH - marginPx) {
        belowY.coerceAtLeast(marginPx)
    } else {
        (anchorPx.second - lineHeightPx - maxPopupH).coerceIn(marginPx, (containerH - maxPopupH - marginPx).coerceAtLeast(marginPx))
    }

    val listState = rememberLazyListState()
    LaunchedEffect(popup.selectedIndex, filtered.size) {
        if (popup.selectedIndex in filtered.indices) {
            listState.animateScrollToItem(popup.selectedIndex)
        }
    }

    val popupShape = RoundedCornerShape(8.dp)
    Column(
        Modifier
            .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
            .floatingEntry(initialScale = 0.96f, durationMs = 120)
            .width(popupWidthDp)
            .heightIn(max = maxHeightDp)
            .shadow(10.dp, popupShape, ambientColor = c.widgetShadow, spotColor = c.widgetShadow)
            .background(c.menuBackground, popupShape)
            .border(1.dp, c.menuBorder, popupShape)
            .padding(4.dp),
    ) {
        if (filtered.isEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (popup.loading) "Loading suggestions…" else "No suggestions",
                    color = c.descriptionForeground,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                PopupCloseButton("Dismiss suggestions", c.descriptionForeground, iconSize = 14.dp, onDismiss = onDismiss)
            }
        } else {
            LazyColumn(state = listState, modifier = Modifier.fillMaxWidth()) {
                itemsIndexed(filtered) { index, item ->
                    val selected = index == popup.selectedIndex
                    Row(
                        Modifier
                            .fillMaxWidth()
                            // Every row is a 48 dp target of its own: rows share no tap area.
                            .heightIn(min = MinTouchTarget)
                            .testTag("completion-row")
                            // One TalkBack stop per row ("fn, Snippet: Function"), announced as selected when highlighted.
                            .semantics(mergeDescendants = true) { this.selected = selected }
                            .clip(RoundedCornerShape(6.dp))
                            .background(RowColors.completionBackground(selected, c))
                            .clickable { onSelect(item) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            item.label,
                            color = RowColors.completionLabel(selected, c),
                            fontSize = 13.sp,
                            fontFamily = JetBrainsMonoFontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        val detail = item.detail?.takeIf { it.isNotBlank() }
                        if (detail != null) {
                            Spacer(Modifier.width(10.dp))
                            Text(
                                detail,
                                color = RowColors.completionDetail(selected, c),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HoverCard(
    state: WorkbenchState,
    hover: HoverPopupState,
    anchorPx: Pair<Float, Float>,
    lineHeightPx: Float,
    maxContainerWidth: Dp,
    maxContainerHeight: Dp,
    onDismiss: () -> Unit,
) {
    val c = LocalWorkbenchColors.current
    val density = LocalDensity.current
    val maxWidthDp = minOf(maxContainerWidth - 16.dp, 360.dp).coerceAtLeast(180.dp)
    val maxHeightDp = minOf(maxContainerHeight - 16.dp, 200.dp).coerceAtLeast(80.dp)

    val containerW = with(density) { maxContainerWidth.toPx() }
    val containerH = with(density) { maxContainerHeight.toPx() }
    val cardW = with(density) { maxWidthDp.toPx() }
    val maxCardH = with(density) { maxHeightDp.toPx() }
    val marginPx = with(density) { 8.dp.toPx() }

    val xPx = anchorPx.first.coerceIn(marginPx, (containerW - cardW - marginPx).coerceAtLeast(marginPx))
    val belowY = anchorPx.second
    val yPx = if (belowY + maxCardH <= containerH - marginPx) {
        belowY.coerceAtLeast(marginPx)
    } else {
        (anchorPx.second - lineHeightPx - maxCardH).coerceIn(marginPx, (containerH - maxCardH - marginPx).coerceAtLeast(marginPx))
    }

    val cardShape = RoundedCornerShape(8.dp)
    Column(
        Modifier
            .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
            .floatingEntry(initialScale = 0.96f, durationMs = 120)
            .widthIn(min = 160.dp, max = maxWidthDp)
            .heightIn(max = maxHeightDp)
            .shadow(10.dp, cardShape, ambientColor = c.widgetShadow, spotColor = c.widgetShadow)
            .background(c.menuBackground, cardShape)
            .border(1.dp, c.menuBorder, cardShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            key(hover) {
                val sections = remember(hover.text) { replySections(hover.text.take(16_384)) }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    sections.forEach { section ->
                        val lang = section.language
                        if (lang != null) {
                            Box(Modifier.fillMaxWidth().background(c.panelBackground, RoundedCornerShape(5.dp)).padding(7.dp)) {
                                HighlightedCode(section.text, lang, null, c.descriptionForeground)
                            }
                        } else {
                            val text = remember(section.text, c) { formatExplanation(section.text.trim(), c.textLinkForeground) }
                            Text(text, color = c.menuForeground, fontSize = 13.sp, lineHeight = 19.sp)
                        }
                    }
                    if (hover.text.length > 16_384) {
                        Text("Long response shortened", color = c.descriptionForeground, fontSize = 12.sp)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        for ((label, references) in listOf("Definition" to false, "References" to true)) {
                            androidx.compose.material3.TextButton(
                                onClick = { state.lsp.navigate(references) },
                                modifier = Modifier.weight(1f),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(3.dp),
                            ) {
                                Text(label, color = readableOn(c.textLinkForeground, c.menuBackground), fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            PopupCloseButton("Dismiss hover", c.descriptionForeground, iconSize = 16.dp, onDismiss = onDismiss)
        }
    }
}

/** The completion and hover popups' close control: a 32 dp button around a small icon, named for screen readers. */
@Composable
internal fun PopupCloseButton(description: String, tint: Color, iconSize: Dp, onDismiss: () -> Unit) {
    Box(
        Modifier.size(32.dp).clickable(role = Role.Button, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Default.Close, description, tint = tint, modifier = Modifier.size(iconSize))
    }
}
