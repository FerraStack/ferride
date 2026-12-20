package dev.ferride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.EditorTab
import dev.ferride.workbench.PaletteMode
import dev.ferride.workbench.SideView
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState

internal fun useFocusHeader(layout: String, keyboardUp: Boolean, tabCount: Int = 2): Boolean =
    layout == "focus" || layout == "auto" && (keyboardUp || tabCount <= 1)

/** Keep the open-editor list and commands fixed while the file strip scrolls between them. */
@Composable
internal fun PhoneTabHeader(state: WorkbenchState, onEditors: () -> Unit) {
    val c = LocalWorkbenchColors.current
    BoxWithConstraints(Modifier.fillMaxWidth().background(c.activityBarBackground).testTag("phone-tab-header")) {
        val actionWidth = if (maxWidth >= 336.dp) 48.dp else 40.dp
        val previewWidth = if (state.activeTab.hasMarkdownPreview()) 38.dp else 0.dp
        val showChat = maxWidth >= 360.dp && !state.activeTab.hasMarkdownPreview()
        val maxTabWidth = (maxWidth - actionWidth * (if (showChat) 3 else 2) - previewWidth).coerceIn(96.dp, 240.dp)
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.width(actionWidth).fillMaxHeight().testTag("phone-open-editors")
                    .clickable(role = Role.Button, onClickLabel = "Open editors", onClick = onEditors),
                contentAlignment = Alignment.Center,
            ) {
                CodiconIcon(Codicon.FILES, c.activityBarForeground, size = 20.dp, description = "Open editors in ${state.backend.name}")
            }
            TabStrip(state, state.activeGroup, Modifier.weight(1f).fillMaxHeight(), maxTabWidth)
            if (showChat) {
                BarIcon(Icons.Outlined.ChatBubbleOutline, "Open Local Chat", c.activityBarForeground, size = actionWidth, iconSize = 20.dp) {
                    state.commands.execute(CommandIds.LOCAL_CHAT)
                }
            }
            BarIcon(Icons.Default.MoreHoriz, "Show All Commands", c.activityBarForeground, size = actionWidth) {
                state.commands.execute(CommandIds.SHOW_COMMANDS)
            }
        }
    }
}

private fun folderLabel(state: WorkbenchState, tab: EditorTab): String {
    if (tab.kind == TabKind.SettingsJson) return "User"
    if (tab.kind != TabKind.File && tab.kind != TabKind.MarkdownPreview) return "Ferride"
    val source = if (tab.kind == TabKind.MarkdownPreview) state.previewSourcePath(tab) else tab.path
    val folder = source.removePrefix(state.backend.root).trimStart('/').substringBeforeLast('/', "")
    return if (folder.isEmpty()) state.backend.name else "${state.backend.name} / $folder"
}

/** Header for typing. The sheet lives above both header modes so dismissing the IME won't close it. */
@Composable
internal fun PhoneEditorHeader(state: WorkbenchState, tab: EditorTab, onEditors: () -> Unit) {
    val c = LocalWorkbenchColors.current
    Column(Modifier.fillMaxWidth().background(c.activityBarBackground).testTag("phone-focus-header")) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClickLabel = "Open editors", onClick = onEditors)
                    .testTag("phone-open-editors").padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FileIcon(tab.name, c.chromeSurface())
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tab.name, color = c.activityBarForeground, fontSize = 15.sp, lineHeight = 19.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (tab.dirty) DirtyMarker()
                        Icon(Icons.Default.KeyboardArrowDown, null, tint = c.descriptionForeground, modifier = Modifier.size(16.dp))
                    }
                    Text(
                        folderLabel(state, tab), color = readableOn(c.descriptionForeground, c.chromeSurface()),
                        fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            BarIcon(Icons.Outlined.ChatBubbleOutline, "Open Local Chat", c.activityBarForeground, size = 46.dp, iconSize = 20.dp) {
                state.commands.execute(CommandIds.LOCAL_CHAT)
            }
            if (tab.hasMarkdownPreview()) {
                PreviewTitleAction(state, state.activeGroup, c.activityBarForeground, 48.dp)
            } else {
                BarIcon(Codicons.sourceControl, "Show Source Control", c.activityBarForeground, size = 48.dp, iconSize = 20.dp) {
                    state.showView(SideView.SourceControl)
                }
            }
            BarIcon(Icons.Default.MoreHoriz, "Show All Commands", c.activityBarForeground, size = 48.dp) {
                state.commands.execute(CommandIds.SHOW_COMMANDS)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.panelBorder))
    }
}

@Composable
private fun DirtyMarker() {
    val c = LocalWorkbenchColors.current
    Box(
        Modifier.padding(horizontal = 5.dp).size(7.dp).background(c.focusBorder, CircleShape)
            .semantics { stateDescription = "Unsaved changes" },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OpenEditorsSheet(state: WorkbenchState, dismiss: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val group = state.activeGroup
    val active = group.activeTab
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.quickInputBackground,
        contentColor = c.inputForeground,
        modifier = Modifier.testTag("phone-editors-sheet"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Open editors", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    state.backend.name, color = readableOn(c.descriptionForeground, c.quickInputBackground),
                    fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            BarIcon(Icons.Outlined.Search, "Search files", c.inputForeground, size = 48.dp) {
                dismiss()
                state.openPalette(PaletteMode.Files)
            }
            if (active?.kind == TabKind.File) {
                BarIcon(Icons.Outlined.Code, "Go to symbol", c.inputForeground, size = 48.dp) {
                    dismiss()
                    state.openPalette(PaletteMode.Symbols)
                }
            }
            BarIcon(Icons.Default.Close, "Dismiss open editors", c.inputForeground, size = 48.dp, onClick = dismiss)
        }
        LazyColumn(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            val edited = state.lastEditedTab
            if (edited != null) {
                item {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) {
                                dismiss()
                                state.resumeEditing(edited)
                            }.heightIn(min = 48.dp).padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Back to last edit", color = c.textLinkForeground, fontSize = 14.sp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            edited.name, color = readableOn(c.descriptionForeground, c.quickInputBackground),
                            fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            itemsIndexed(group.tabs) { index, tab ->
                val current = tab === active
                val surface = if (current) c.listActiveSelectionBackground else c.quickInputBackground
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(surface),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 56.dp)
                            .semantics { selected = current }
                            .clickable(role = Role.Tab) {
                                dismiss()
                                state.selectTab(index, group)
                            }.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FileIcon(tab.name, surface)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    tab.name, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                    color = readableOn(c.inputForeground, surface), modifier = Modifier.weight(1f, fill = false),
                                )
                                if (tab.dirty) DirtyMarker()
                            }
                            // Keep the full relative directory available for duplicate basenames.
                            Text(folderLabel(state, tab), fontSize = 12.sp, color = readableOn(c.descriptionForeground, surface))
                        }
                    }
                    BarIcon(Icons.Default.Close, "Close ${tab.name}", readableOn(c.descriptionForeground, surface), size = 48.dp, iconSize = 18.dp) {
                        dismiss()
                        state.requestCloseTab(index, group)
                    }
                }
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ApplicationMenuButton(state, inSheet = true, onCommand = dismiss)
                    Spacer(Modifier.weight(1f))
                    val change = state.scm.reviews.forActiveFile()
                    if (change != null) {
                        Row(
                            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) {
                                    dismiss()
                                    state.scm.reviews.open(change)
                                }.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Codicons.sourceControl, null, tint = c.textLinkForeground, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Review changes", fontSize = 14.sp, color = c.textLinkForeground)
                        }
                    }
                }
            }
        }
    }
}
