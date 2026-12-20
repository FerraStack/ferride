package dev.ferride.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import dev.ferride.core.FerruxStatus
import dev.ferride.scm.GitCommandIds
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.EditorActions
import dev.ferride.editor.EditorModel
import dev.ferride.editor.cursors
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.PaletteMode
import dev.ferride.workbench.problemAtCaret
import dev.ferride.workbench.PanelTab
import dev.ferride.workbench.SideView
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import dev.ferrux.terminal.TerminalKeys
import dev.ferrux.terminal.TerminalView

fun SideView.icon(): ImageVector = when (this) {
    SideView.Explorer -> Icons.Outlined.FileCopy
    SideView.Search -> Icons.Outlined.Search
    SideView.SourceControl -> Codicons.sourceControl
    SideView.Languages -> Icons.Outlined.Extension
}

/**
 * Activity Bar: the left rail of medium and expanded windows. The active view gets VS Code's 2dp accent bar; the gear
 * opens the Settings editor. A phone has no rail: the same views sit in its bottom row ([PhoneNavRow]).
 */
@Composable
fun ActivityBar(state: WorkbenchState) {
    val c = LocalWorkbenchColors.current
    val settingsActive = state.activeTab?.kind == TabKind.Settings
    Row(Modifier.fillMaxHeight()) {
        Column(
            Modifier.width(48.dp).fillMaxHeight().background(c.activityBarBackground),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SideView.entries.forEach { v ->
                val active = state.activeView == v && state.sideBarVisible && !settingsActive
                val badge = if (v == SideView.SourceControl) state.scm.count else 0
                ActivityItem(v.icon(), v.title, active, vertical = true, badge = badge) { state.showView(v) }
            }
            Spacer(Modifier.weight(1f))
            ActivityItem(Icons.Outlined.Settings, "Settings", settingsActive, vertical = true) {
                state.commands.execute(CommandIds.OPEN_SETTINGS)
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(c.panelBorder))
    }
}

/**
 * One view of the Activity Bar (a rail, [vertical]) or of the phone's bottom row: the icon, the selected accent (a bar
 * on the left in the rail, on top in the row) and the pending-changes badge.
 */
@Composable
internal fun ActivityItem(
    icon: ImageVector,
    label: String,
    active: Boolean,
    vertical: Boolean,
    modifier: Modifier = Modifier,
    badge: Int = 0,
    onClick: () -> Unit,
) {
    val c = LocalWorkbenchColors.current
    val tint by animateColorAsState(
        if (active) c.activityBarForeground else c.activityBarInactiveForeground,
        animationSpec = Motion.ColorTween,
        label = "activityTint",
    )
    Box(modifier, contentAlignment = if (vertical) Alignment.CenterStart else Alignment.TopCenter) {
        BarIcon(
            icon,
            if (badge > 0) "$label ($badge pending changes)" else label,
            tint,
            modifier = Modifier.semantics { this.selected = active },
            size = 48.dp,
            iconSize = 24.dp,
            onClick = onClick,
        )
        AnimatedVisibility(
            visible = active,
            enter = fadeIn(Motion.FastFloatTween) + scaleIn(Motion.FastFloatTween, initialScale = 0.6f),
            exit = fadeOut(Motion.FastFloatTween) + scaleOut(Motion.FastFloatTween, targetScale = 0.6f),
        ) {
            val indicator = if (vertical) Modifier.width(2.5.dp).height(28.dp) else Modifier.width(28.dp).height(2.5.dp)
            Box(indicator.clip(RoundedCornerShape(50)).background(c.activityBarActiveBorder))
        }
        if (badge > 0) ActivityBadge(badge, Modifier.align(Alignment.TopStart).padding(start = 24.dp, top = 24.dp))
    }
}

private data class MenuEntry(val label: String, val commandId: String)

private val MENUS: List<Pair<String, List<MenuEntry>>> = listOf(
    "File" to listOf(
        MenuEntry("Go to File…", CommandIds.QUICK_OPEN),
        MenuEntry("Save", CommandIds.SAVE),
        MenuEntry("Save All", CommandIds.SAVE_ALL),
        MenuEntry("Close Editor", CommandIds.CLOSE_EDITOR),
        MenuEntry("Settings", CommandIds.OPEN_SETTINGS),
    ),
    "Edit" to listOf(
        MenuEntry("Undo", CommandIds.UNDO),
        MenuEntry("Redo", CommandIds.REDO),
        MenuEntry("Cut", CommandIds.CUT),
        MenuEntry("Copy", CommandIds.COPY),
        MenuEntry("Paste", CommandIds.PASTE),
        MenuEntry("Local Chat…", CommandIds.LOCAL_CHAT),
        MenuEntry("Explain with Lomio…", CommandIds.EXPLAIN_SELECTION),
        MenuEntry("Find", CommandIds.FIND),
        MenuEntry("Replace", CommandIds.REPLACE),
    ),
    "View" to listOf(
        MenuEntry("Command Palette…", CommandIds.SHOW_COMMANDS),
        MenuEntry("Go Back", CommandIds.GO_BACK),
        MenuEntry("Back to Last Edit", CommandIds.LAST_EDIT),
        MenuEntry("Go to Definition", CommandIds.DEFINITION),
        MenuEntry("Find All References", CommandIds.REFERENCES),
        MenuEntry("Explorer", CommandIds.VIEW_EXPLORER),
        MenuEntry("Search", CommandIds.VIEW_SEARCH),
        MenuEntry("Problems", CommandIds.VIEW_PROBLEMS),
        MenuEntry("Terminal", CommandIds.TOGGLE_TERMINAL),
        MenuEntry("Terminal Tools…", CommandIds.TERMINAL_TOOLS),
        MenuEntry("Word Wrap", CommandIds.TOGGLE_WORD_WRAP),
        MenuEntry("Toggle Primary Side Bar", CommandIds.TOGGLE_SIDEBAR),
        MenuEntry("Toggle Panel", CommandIds.TOGGLE_PANEL),
    ),
)

@Composable
private fun MenuItems(state: WorkbenchState, entries: List<MenuEntry>, dismiss: () -> Unit) {
    val c = LocalWorkbenchColors.current
    entries.forEach { e ->
        val cmd = state.commands.get(e.commandId)
        val enabled = cmd?.enabled?.invoke() ?: false
        DropdownMenuItem(
            text = {
                Row(Modifier.widthIn(min = 200.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        e.label,
                        color = if (enabled) c.inputForeground else c.descriptionForeground,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    cmd?.keybinding?.let { Text(it.label, color = c.descriptionForeground, fontSize = 12.sp) }
                }
            },
            enabled = enabled,
            onClick = {
                dismiss()
                state.commands.execute(e.commandId)
            },
        )
    }
}

@Composable
internal fun ApplicationMenuButton(state: WorkbenchState, inSheet: Boolean = false, onCommand: () -> Unit = {}) {
    val c = LocalWorkbenchColors.current
    var open by remember { mutableStateOf(false) }
    Box {
        if (inSheet) {
            Row(
                Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Application Menu") { open = true }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Menu, null, tint = c.inputForeground, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text("Menu", color = c.inputForeground, fontSize = 14.sp)
            }
        } else {
            BarIcon(Icons.Default.Menu, "Application Menu", c.activityBarForeground, size = 36.dp, iconSize = 20.dp) {
                open = true
            }
        }
        DropdownMenu(open, { open = false }, Modifier.background(c.quickInputBackground)) {
            MENUS.forEachIndexed { i, (title, entries) ->
                if (i > 0) HorizontalDivider(color = c.panelBorder)
                Text(
                    title.uppercase(),
                    color = c.descriptionForeground,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
                MenuItems(state, entries) {
                    open = false
                    onCommand()
                }
            }
        }
    }
}

/**
 * Title bar: menus (a "File Edit View" menu bar on wide screens, a hamburger
 * on phones), VS Code's command center pill in the middle, and the palette button.
 */
@Composable
fun TitleBar(state: WorkbenchState, wide: Boolean) {
    val c = LocalWorkbenchColors.current
    Column(Modifier.fillMaxWidth().background(c.activityBarBackground)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 4.dp)) {
            Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                if (wide) {
                    MENUS.forEach { (title, entries) ->
                        var open by remember { mutableStateOf(false) }
                        Box {
                            Text(
                                title,
                                color = c.activityBarForeground,
                                fontSize = 13.sp,
                                modifier = Modifier.clickable { open = true }.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                            DropdownMenu(open, { open = false }, Modifier.background(c.quickInputBackground)) {
                                MenuItems(state, entries) { open = false }
                            }
                        }
                    }
                } else {
                    ApplicationMenuButton(state)
                }
            }
            // Command center.
            val commandCenterShape = RoundedCornerShape(10.dp)
            val centerInteraction = remember { MutableInteractionSource() }
            Row(
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth(if (wide) 0.38f else 0.66f)
                    .heightIn(min = 30.dp)
                    .tactilePressSurface(centerInteraction, c.listHoverBackground, cornerRadius = 10.dp, restColor = c.inputBackground)
                    .border(1.dp, c.inputBorder, commandCenterShape)
                    .clickable(
                        interactionSource = centerInteraction,
                        indication = null,
                        onClickLabel = "Search files",
                    ) { state.openPalette(PaletteMode.Files) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Outlined.Search, null, tint = c.descriptionForeground, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                // A long folder name is cut with an ellipsis instead of running under the icon.
                Text(
                    state.backend.name,
                    color = c.inputForeground,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp),
                )
            }
            BarIcon(
                Icons.Default.MoreHoriz,
                "Show All Commands",
                c.activityBarForeground,
                modifier = Modifier.align(Alignment.CenterEnd),
                size = 36.dp,
                iconSize = 20.dp,
            ) { state.commands.execute(CommandIds.SHOW_COMMANDS) }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.panelBorder))
    }
}

/**
 * The cursors the focused editor shows: right after a change of group the document's are still the other view's. A view
 * that has not switched to this document yet is not asked. Shared by the status bar and the phone's status sheet.
 */
internal fun focusedCursors(state: WorkbenchState, m: EditorModel) =
    (state.editor as? CodeEditorView)?.takeIf { it.model === m }?.shownCursors() ?: m.cursors()

/** The primary caret as the status bar and the phone's tiles word it: `Ln 4, Col 15`. */
internal fun caretText(m: EditorModel, head: Int): String {
    val line = m.lineOfOffset(head)
    return "Ln ${line + 1}, Col ${head - m.lineStart(line) + 1}"
}

/**
 * VS Code's status bar on medium and expanded windows: Ferrux, branch, problems, then cursor/indent/encoding/EOL/
 * language/LSP. A phone has no status bar; the same items are tiles of [PhoneStatusSheet].
 */
@Composable
fun StatusBar(state: WorkbenchState, wide: Boolean) {
    val c = LocalWorkbenchColors.current
    val tab = state.activeTab
    tab?.revision // recompose on cursor moves and edits
    val fg = c.statusBarForeground
    // At least 24 dp; grows with the font scale so the 12 sp text is never cut at the top and bottom.
    Row(
        Modifier.fillMaxWidth().heightIn(min = 24.dp).background(c.statusBarBackground).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The left group takes the room the right group leaves, so a long branch name is shortened
        // with an ellipsis instead of pushing the cursor position and language off the screen.
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            StatusItem(Icons.Outlined.Terminal, ferruxLabel(state.ferrux)) {
                state.commands.execute(CommandIds.TOGGLE_TERMINAL)
            }
            ScmStatusItems(state)
            Row(
                Modifier.heightIn(min = 24.dp).clickable { state.commands.execute(CommandIds.VIEW_PROBLEMS) }.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.ErrorOutline, "Errors", tint = fg, modifier = Modifier.size(14.dp))
                Text(" ${state.errorCount} ", color = fg, fontSize = 12.sp, maxLines = 1)
                Icon(Icons.Outlined.WarningAmber, "Warnings", tint = fg, modifier = Modifier.size(14.dp))
                Text(" ${state.warningCount}", color = fg, fontSize = 12.sp, maxLines = 1)
            }
        }
        val m = tab?.model?.takeIf { !it.isClosed }
        if (m != null) {
            val cursors = focusedCursors(state, m)
            val at = caretText(m, cursors.main.head)
            val count = cursors.all.size
            val chars = cursors.all.sumOf { it.end - it.start }
            // Always the primary caret's position. A wide window adds how many cursors and how much is
            // selected (VS Code's words). A narrower one has room for neither beside it: with several
            // cursors their number goes on a second line, worded to be no wider than the position, so
            // no other item gives up room for it.
            val position = if (wide) {
                val extra = listOfNotNull("$count selections".takeIf { count > 1 }, "$chars selected".takeIf { chars > 0 })
                at + if (extra.isEmpty()) "" else extra.joinToString(", ", " (", ")")
            } else {
                at + if (count > 1) "\n$count cursors" else ""
            }
            StatusItem(null, position, maxLines = 2) { state.commands.execute(CommandIds.GOTO_LINE) }
            val s = state.settings
            StatusItem(null, if (s.insertSpaces) "Spaces: ${s.tabSize}" else "Tab Size: ${s.tabSize}") {
                state.openSettings()
            }
            // VS Code's short form: "Windows 1252" for "Western (Windows 1252)".
            val enc = tab.encodingLabel.substringAfter('(').substringBefore(')')
            StatusItem(null, enc) { state.commands.execute(CommandIds.CHANGE_ENCODING) }
            // Plain label: Ferride has no end-of-line picker, so it isn't a (dead) button.
            StatusLabel("LF")
            StatusItem(null, languageDisplayName(m.language)) { state.commands.execute(CommandIds.CHANGE_LANGUAGE_MODE) }
            StatusItem(null, "{ } LSP: ${state.lsp.statusSummary(tab)}") { state.showView(SideView.Languages) }
        }
        StatusItem(Icons.Outlined.Notifications, null, description = "Notifications") { state.showPanel(PanelTab.Output) }
    }
}

/** VS Code's activity bar badge: a pill in the lower right of the icon (`activityBarBadge.*`). */
@Composable
private fun ActivityBadge(count: Int, modifier: Modifier = Modifier) {
    val c = LocalWorkbenchColors.current
    Box(
        modifier.heightIn(min = 16.dp).widthIn(min = 16.dp).background(c.activityBarBadgeBackground, RoundedCornerShape(50)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (count > 999) "999+" else count.toString(),
            color = c.activityBarBadgeForeground,
            fontSize = 9.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/**
 * The git items of the status bar: the branch (`main*`, opens "Checkout to...") and the sync item
 * (`1↓ 2↑`, or the cloud to publish a branch without upstream).
 */
@Composable
private fun RowScope.ScmStatusItems(state: WorkbenchState) {
    val scm = state.scm
    val head = scm.head
    val label = scm.headLabel
    if (head == null || label == null) {
        state.branch?.let { StatusItem(Codicons.sourceControl, it, flexible = true) { state.showView(SideView.SourceControl) } }
        return
    }
    StatusItem(Codicons.sourceControl, label, flexible = true) { state.commands.execute(GitCommandIds.CHECKOUT) }
    when {
        scm.operation != null -> StatusItem(Codicons.sync, null, description = "Syncing")
        head.upstream != null -> {
            StatusItem(Codicons.sync, "${head.behind}↓ ${head.ahead}↑", description = "Sync Changes") {
                state.commands.execute(GitCommandIds.SYNC)
            }
        }
        head.branch != null && head.commit != null ->
            StatusItem(Codicons.cloudUpload, null, description = "Publish Branch") { state.commands.execute(GitCommandIds.PUBLISH) }
    }
}

fun ferruxLabel(s: FerruxStatus) = when (s) {
    FerruxStatus.NotInstalled -> "Ferrux: not installed"
    FerruxStatus.NotPaired -> "Ferrux: not paired"
    is FerruxStatus.Unavailable -> "Ferrux: unavailable"
    is FerruxStatus.Ready -> "Ferrux"
}

/**
 * One clickable status bar entry. [description] names an icon-only item for screen readers; [flexible]
 * lets a long label shrink (ellipsis) to the room left instead of pushing its neighbours away.
 */
@Composable
private fun RowScope.StatusItem(
    icon: ImageVector?,
    text: String?,
    description: String? = null,
    flexible: Boolean = false,
    maxLines: Int = 1,
    onClick: (() -> Unit)? = null,
) {
    val c = LocalWorkbenchColors.current
    val sizing = if (flexible) Modifier.weight(1f, fill = false) else Modifier
    val action = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    Row(
        sizing.heightIn(min = 24.dp).then(action).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, description, tint = c.statusBarForeground, modifier = Modifier.size(14.dp))
            if (text != null) Spacer(Modifier.width(4.dp))
        }
        if (text != null) {
            Text(text, color = c.statusBarForeground, fontSize = 12.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A status bar entry that only shows information (no action). */
@Composable
private fun StatusLabel(text: String) {
    val c = LocalWorkbenchColors.current
    Text(
        text,
        color = c.statusBarForeground,
        fontSize = 12.sp,
        maxLines = 1,
        modifier = Modifier.padding(horizontal = 6.dp),
    )
}

/** Touch target of a symbols-row key (Material's 48 dp minimum). */
private val KEY_SIZE = 48.dp

private data class ShellKey(val label: String, val description: String, val send: (TerminalView) -> Unit)
private val SHELL_KEYS = listOf(
    ShellKey("Esc", "Escape") { it.sendKey(TerminalKeys.ESCAPE) },
    ShellKey("Tab", "Tab") { it.sendKey(TerminalKeys.TAB) },
    ShellKey("↑", "up") { it.sendKey(TerminalKeys.UP) },
    ShellKey("↓", "down") { it.sendKey(TerminalKeys.DOWN) },
    ShellKey("/", "slash") { it.sendText("/") },
    ShellKey("←", "left") { it.sendKey(TerminalKeys.LEFT) },
    ShellKey("→", "right") { it.sendKey(TerminalKeys.RIGHT) },
    ShellKey("Ctrl+C", "interrupt") { it.sendText("\u0003") },
    ShellKey("Home", "Home") { it.sendKey(TerminalKeys.HOME) },
    ShellKey("End", "End") { it.sendKey(TerminalKeys.END) },
    ShellKey("-", "hyphen") { it.sendText("-") },
    ShellKey("|", "pipe") { it.sendText("|") },
    ShellKey("~", "tilde") { it.sendText("~") },
)

@Composable
private fun RowScope.TerminalExtraKeys(state: WorkbenchState, view: TerminalView) {
    val c = LocalWorkbenchColors.current
    val session = state.terminalSession
    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
        SHELL_KEYS.forEach { key ->
            val interaction = remember { MutableInteractionSource() }
            Box(
                Modifier.height(KEY_SIZE).widthIn(min = KEY_SIZE)
                    .padding(horizontal = 1.dp, vertical = 4.dp)
                    .tactilePressSurface(interaction, c.listHoverBackground, cornerRadius = 8.dp)
                    .semantics(mergeDescendants = true) { contentDescription = "Terminal ${key.description}" }
                    .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                        if (view.isAttachedToWindow && view.hasFocus() && session != null &&
                            state.terminalSession === session && state.terminalExitCode == null && state.terminalError == null
                        ) key.send(view)
                    }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(key.label, color = c.sideBarForeground, fontSize = 14.sp, fontFamily = JetBrainsMonoFontFamily)
            }
        }
    }
}

/** A key of the symbols row: what it shows, what it inserts/does, and long-press alternates. */
private data class ExtraKey(
    val label: String,
    val description: String = label,
    val alternates: List<String> = emptyList(),
    val action: (WorkbenchState, EditorActions) -> Unit,
)

private fun ins(s: String, vararg alternates: String) =
    ExtraKey(s, s, alternates.toList()) { _, e -> e.insertText(s) }

private val EXTRA_KEYS: List<ExtraKey> = listOf(
    ExtraKey("←", "Cursor left") { _, e -> e.moveCursor(EditorActions.Direction.Left) },
    ExtraKey("→", "Cursor right") { _, e -> e.moveCursor(EditorActions.Direction.Right) },
    ins("(", "()", "[", "]", "{", "}"),
    ExtraKey("⇥", "Tab") { _, e -> e.indent() },
    ExtraKey("Esc", "Escape") { st, _ -> st.escape() },
    ExtraKey("↑", "Cursor up") { _, e -> e.moveCursor(EditorActions.Direction.Up) },
    ExtraKey("↓", "Cursor down") { _, e -> e.moveCursor(EditorActions.Direction.Down) },
    ins(")", "]", "}"),
    ins("{", "{}", "}"),
    ins("}"),
    ins("[", "[]", "]"),
    ins("]"),
    ins(";", ";\n"),
    ins(":", "::"),
    ins("\"", "\"\"", "`"),
    ins("'", "''", "`"),
    ins("=", "==", "=>", "!=", "==="),
    ins("<", "<=", "</", "<>"),
    ins(">", ">=", "->", "=>"),
    ins("/", "//", "\\", "/*"),
    ins("|", "||"),
    ins("&", "&&"),
    ins("_", "-", "__"),
    ins("-", "->", "--", "+"),
    ins("+", "+=", "++"),
    ins("*", "**", "*="),
    ins("!", "!="),
    ins("#", "#["),
    ins("$", "\${"),
    ins(".", "..", "..."),
    ins(",", ", "),
)

/**
 * Extra keys above the soft keyboard: Esc, Tab, arrows, brackets and common
 * symbols, undo/redo. Equal-width monospace keys with press feedback; long
 * press shows alternates (e.g. `(` → `()` `[` `]` `{` `}`).
 *
 * [leading] (a phone's status panel button) stays pinned at the left edge; only the keys scroll.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SymbolsRow(state: WorkbenchState, leading: (@Composable () -> Unit)? = null) {
    val c = LocalWorkbenchColors.current
    val haptics = LocalHapticFeedback.current
    val popupGap = with(LocalDensity.current) { 4.dp.roundToPx() }
    val popupPosition = remember(popupGap) { KeyAlternatesPosition(popupGap) }
    Column(Modifier.fillMaxWidth().background(c.sideBarBackground)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.panelBorder))
        Row(
            Modifier.fillMaxWidth().heightIn(min = KEY_SIZE),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Box(Modifier.width(1.dp).height(24.dp).background(c.panelBorder))
            }
            val terminal = LocalFocusedTerminal.current?.value
            if (terminal != null) {
                TerminalExtraKeys(state, terminal)
                return@Row
            }
            EditingActions(state)
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EXTRA_KEYS.forEach { key ->
                    var showAlternates by remember { mutableStateOf(false) }
                    val keyInteraction = remember { MutableInteractionSource() }
                    Box(
                        Modifier
                            .width(KEY_SIZE)
                            .height(KEY_SIZE)
                            .padding(horizontal = 1.dp, vertical = 4.dp)
                            .tactilePressSurface(keyInteraction, c.listHoverBackground, cornerRadius = 8.dp)
                            // "⇥" and "←" are read out as symbol names; say what the key does instead.
                            .semantics(mergeDescendants = true) {
                                contentDescription = key.description
                                role = Role.Button
                            }
                            .combinedClickable(
                                interactionSource = keyInteraction,
                                indication = null,
                                onClickLabel = key.description,
                                onLongClick = if (key.alternates.isNotEmpty()) ({
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    showAlternates = true
                                }) else null,
                            ) { state.editor?.let { key.action(state, it) } },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(key.label, color = c.sideBarForeground, fontSize = 15.sp, fontFamily = JetBrainsMonoFontFamily)
                        if (key.alternates.isNotEmpty()) {
                            // Small hint dot for keys with alternates.
                            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).size(3.dp).background(c.descriptionForeground, RoundedCornerShape(50)))
                        }
                        if (showAlternates) {
                            Popup(popupPositionProvider = popupPosition, onDismissRequest = { showAlternates = false }) {
                                Row(
                                    Modifier
                                        .floatingEntry(initialScale = 0.92f, durationMs = 110)
                                        .background(c.quickInputBackground, RoundedCornerShape(8.dp))
                                        .border(1.dp, c.panelBorder, RoundedCornerShape(8.dp))
                                        .padding(4.dp),
                                ) {
                                    key.alternates.forEach { alt ->
                                        Box(
                                            Modifier.widthIn(min = 40.dp).height(40.dp).clickable(role = Role.Button) {
                                                showAlternates = false
                                                state.editor?.insertText(alt)
                                            },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                alt.replace("\n", "⏎"),
                                                color = c.inputForeground,
                                                fontSize = 15.sp,
                                                fontFamily = JetBrainsMonoFontFamily,
                                                modifier = Modifier.padding(horizontal = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            ReviewAtCaret(state)
        }
    }
}

/** Anchor the alternates above the whole key and keep the popup inside the visible (IME-adjusted) window. */
internal class KeyAlternatesPosition(private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2
        val above = anchorBounds.top - gap - popupContentSize.height
        val y = if (above >= 0) above else anchorBounds.bottom + gap
        return IntOffset(
            x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}

/** Keep the high-frequency actions in place when scrolling to punctuation. */
@Composable
private fun EditingActions(state: WorkbenchState) {
    val c = LocalWorkbenchColors.current
    val tab = state.activeTab ?: return
    tab.revision
    val model = tab.model?.takeUnless { it.isClosed } ?: return
    BarIcon(Icons.AutoMirrored.Filled.Undo, "Undo", c.sideBarForeground, size = KEY_SIZE, iconSize = 20.dp, enabled = model.canUndo) {
        state.editor?.undo()
    }
    BarIcon(Icons.AutoMirrored.Filled.Redo, "Redo", c.sideBarForeground, size = KEY_SIZE, iconSize = 20.dp, enabled = model.canRedo) {
        state.editor?.redo()
    }
    Box(Modifier.width(1.dp).height(24.dp).background(c.panelBorder))
}

/** The trailing edge is free. Inserting this before Undo would move the keys under a typing thumb. */
@Composable
private fun ReviewAtCaret(state: WorkbenchState) {
    val tab = state.activeTab ?: return
    val problem = state.problemAtCaret() ?: return
    val c = LocalWorkbenchColors.current
    Box(Modifier.size(KEY_SIZE), contentAlignment = Alignment.Center) {
        Box(Modifier.size(38.dp).background(c.buttonBackground, RoundedCornerShape(10.dp)))
        BarIcon(Icons.Outlined.Lightbulb, "Review problem", c.buttonForeground, size = KEY_SIZE, iconSize = 22.dp) {
            state.problemReview = tab to problem
        }
    }
}
