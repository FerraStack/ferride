package dev.ferride.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ferrastack.local.LocalChat as Wire
import dev.ferride.BuildConfig
import dev.ferride.host.LomioConnection
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.ChatEdit
import dev.ferride.workbench.LocalAssistant
import dev.ferride.workbench.WorkbenchState
import dev.ferride.workbench.applyChatEdit
import dev.ferride.workbench.captureCode
import dev.ferride.workbench.replySections

@Composable
internal fun ToolWindow(dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalWorkbenchColors.current
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val chrome = workbenchChrome(c.sideBarBackground)
        SystemBarAppearance(status = chrome, navigation = chrome)
        Box(Modifier.fillMaxSize().background(chrome).safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxSize().background(c.editorBackground),
                content = content,
            )
        }
    }
}

@Composable
internal fun LocalChatWindow(state: WorkbenchState) {
    val chat = state.assistant
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val connection = remember(chat, context) { LomioConnection(context.applicationContext, chat) }
    fun reconnect() {
        if (!chat.busy) {
            connection.close()
            connection.connect()
        }
    }
    DisposableEffect(connection, lifecycle) {
        // Re-check access and the model after the user returns from Settings or a memory warning.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reconnect()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); connection.close() }
    }
    var reviewing by remember { mutableStateOf(false) }
    var newChat by remember { mutableStateOf(false) }
    var linking by remember { mutableStateOf(false) }
    val close = { chat.visible = false }
    ToolWindow(dismiss = { if (reviewing) reviewing = false else close() }) {
        val c = LocalWorkbenchColors.current
        val change = chat.proposal
        if (reviewing && change != null) {
            ReviewCodeChange(state, change, back = { reviewing = false })
            return@ToolWindow
        }
        ChatHeader(chat, close, ::reconnect, { newChat = true }, { linking = true })
        HorizontalDivider(color = c.panelBorder)
        ChatTimeline(state, openLomio = { launchLomio(context, chat) }, reconnect = ::reconnect)
        chat.notice?.let { note ->
            Text(
                note, color = c.editorForeground, fontSize = 13.sp, lineHeight = 18.sp,
                modifier = Modifier.fillMaxWidth().background(c.editorLineHighlight)
                    .heightIn(max = 86.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 9.dp),
            )
        }
        if (change != null) {
            Button(
                onClick = { reviewing = true },
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp).fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = c.buttonBackground, contentColor = c.buttonForeground),
            ) { Text("Review changes") }
        }
        if (chat.online && chat.model != null) ChatComposer(state)
    }
    if (newChat || linking) {
        val share = linking
        val copy = share && chat.linked
        fun dismiss() { newChat = false; linking = false }
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(when {
                copy -> "Save a separate copy in Lomio?"
                share -> "Link this chat to Lomio?"
                else -> "Start a new chat?"
            }) },
            text = {
                Text(when {
                    copy -> "Save the editor’s messages and attached code as a new linked chat. The previous version stays in Lomio."
                    share -> "Save these messages, including attached code, and future replies in Lomio. New messages refresh when you return. Only the latest linked chat can be resumed here."
                    chat.needsSave -> "This will clear unsaved messages in Ferride. To keep them, cancel and choose Save as a copy."
                    else -> "This clears the current conversation and unsent draft in Ferride. A copy linked to Lomio stays there."
                })
            },
            confirmButton = {
                TextButton(onClick = { if (share) chat.save(asCopy = copy) else chat.clear(); dismiss() }) {
                    Text(when { copy -> "Save copy"; share -> "Link chat"; else -> "New chat" })
                }
            },
            dismissButton = { TextButton(onClick = ::dismiss) { Text("Cancel") } },
        )
    }
}

private fun launchLomio(context: Context, chat: LocalAssistant) {
    val name = Wire.packageOf("lomio", BuildConfig.DEBUG)
    val intent = context.packageManager.getLaunchIntentForPackage(name)
    if (intent == null || runCatching { context.startActivity(intent) }.isFailure) {
        chat.notice = "Lomio could not be opened. Install it from FerraStack first."
    }
}

@Composable
private fun ChatHeader(
    chat: LocalAssistant, close: () -> Unit, reconnect: () -> Unit, clear: () -> Unit, link: () -> Unit,
) {
    val c = LocalWorkbenchColors.current
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(c.activityBarBackground).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarIcon(Icons.AutoMirrored.Filled.ArrowBack, "Close Local Chat", c.activityBarForeground, size = 48.dp, onClick = close)
        Box(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxWidth().clickable(enabled = chat.online && !chat.busy, onClick = { picking = true })
                    .padding(horizontal = 6.dp, vertical = 9.dp),
            ) {
                Text(
                    when {
                        chat.needsSave -> "Local Chat · unsynced"
                        chat.linked -> "Local Chat · linked"
                        else -> "Local Chat · Lomio"
                    },
                    color = readableOn(c.activityBarInactiveForeground, c.activityBarBackground), fontSize = 12.sp, lineHeight = 16.sp,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val modelName = when {
                        chat.operation == Wire.LOAD -> "Loading model…"
                        chat.model != null -> chat.model!!.name
                        chat.online -> "Choose a model"
                        else -> "On this device"
                    }
                    Text(
                        modelName, color = c.activityBarForeground, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (chat.online) Icon(Icons.Default.KeyboardArrowDown, "Choose local model", Modifier.size(20.dp), tint = c.activityBarForeground)
                }
            }
            DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
                chat.models.forEach { model ->
                    DropdownMenuItem(
                        text = { Text(if (model == chat.model) "✓  ${model.name}" else model.name) },
                        onClick = { picking = false; if (model != chat.model) chat.choose(model.id) },
                    )
                }
                DropdownMenuItem(text = { Text("Open Lomio") }, onClick = { picking = false; launchLomio(context, chat) })
            }
        }
        BarIcon(Icons.Default.Add, "New chat", c.activityBarForeground, size = 44.dp, enabled = !chat.busy, onClick = clear)
        Box {
            BarIcon(Icons.Default.MoreVert, "Chat options", c.activityBarForeground, size = 44.dp) { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (chat.online && chat.turns.isNotEmpty() && !chat.linked) {
                    DropdownMenuItem(text = { Text("Link to Lomio…") }, enabled = !chat.busy, onClick = { menu = false; link() })
                }
                if (chat.linked) {
                    if (chat.online) DropdownMenuItem(text = { Text("Save as a copy") }, enabled = !chat.busy,
                        onClick = { menu = false; link() })
                    DropdownMenuItem(text = { Text("Stop saving to Lomio") }, enabled = !chat.busy,
                        onClick = { menu = false; chat.stopSaving() })
                }
                if (chat.online && chat.needsSave) {
                    DropdownMenuItem(text = { Text("Retry saving") }, enabled = !chat.busy, onClick = { menu = false; chat.save() })
                }
                if (chat.online && (chat.linked || chat.resumable && chat.turns.isEmpty())) {
                    DropdownMenuItem(
                        text = { Text(if (chat.linked) "Refresh linked chat" else "Resume linked chat") },
                        enabled = !chat.busy, onClick = { menu = false; chat.resume() },
                    )
                }
                DropdownMenuItem(text = { Text("Open Lomio") }, onClick = { menu = false; launchLomio(context, chat) })
                DropdownMenuItem(text = { Text("Reconnect") }, enabled = !chat.busy, onClick = { menu = false; reconnect() })
            }
        }
    }
}

@Composable
private fun ColumnScope.ChatTimeline(state: WorkbenchState, openLomio: () -> Unit, reconnect: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val chat = state.assistant
    val list = rememberLazyListState()
    val hasDraft = chat.pending != null
    val count = chat.turns.size + if (hasDraft) 2 else 0
    val dragging by list.interactionSource.collectIsDraggedAsState()
    var follow by remember { mutableStateOf(true) }
    var previousCount by remember { mutableIntStateOf(count) }
    LaunchedEffect(dragging) {
        if (dragging) follow = false
    }
    LaunchedEffect(hasDraft) {
        if (hasDraft) follow = true
    }
    LaunchedEffect(list) {
        snapshotFlow { !list.isScrollInProgress && !list.canScrollForward }.collect { atBottom ->
            if (atBottom) follow = true
        }
    }
    LaunchedEffect(count, chat.partial.length / 80, hasDraft, follow) {
        val before = previousCount
        previousCount = count
        val incomingHistory = !hasDraft && count > before
        if (count == 0 || dragging || (!follow && !incomingHistory)) return@LaunchedEffect
        withFrameNanos { }
        if (list.isScrollInProgress) return@LaunchedEffect
        // A resumed thread or an update from Lomio can contain a long reply.
        // Start at its question. Live generation already reserved both rows.
        if (incomingHistory) {
            list.scrollToItem(if (before == 0) (count - 2).coerceAtLeast(0) else before)
            follow = !list.canScrollForward
            return@LaunchedEffect
        }
        if (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index != count - 1) list.scrollToItem(count - 1)
        val layout = list.layoutInfo
        val last = layout.visibleItemsInfo.lastOrNull() ?: return@LaunchedEffect
        val overflow = last.offset + last.size + layout.afterContentPadding - layout.viewportEndOffset
        if (overflow > 0) list.scrollBy(overflow.toFloat())
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = list, modifier = Modifier.fillMaxSize().testTag("assistant-history"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (count == 0) item {
                Text(if (chat.model == null) "Local models" else "What are we building?",
                    color = c.editorForeground, fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 27.sp)
                Spacer(Modifier.height(8.dp))
                val hint = when {
                    !chat.online -> "Install Lomio, add a model and enable Ferride in Lomio’s settings. No HTTP server needed."
                    chat.model == null -> "Tap Choose a model above to load a downloaded GGUF. Add new models in Lomio."
                    else -> "Your chat stays in memory unless you link it. Only attached text and your conversation go to the model."
                }
                Text(hint, color = readableOn(c.descriptionForeground, c.editorBackground), fontSize = 14.sp, lineHeight = 20.sp)
                if (chat.online && chat.resumable) {
                    TextButton(onClick = chat::resume, enabled = !chat.busy) { Text("Resume linked chat", color = c.textLinkForeground) }
                }
                if (chat.model == null) {
                    Row {
                        TextButton(onClick = openLomio) { Text("Open Lomio", color = c.textLinkForeground) }
                        TextButton(onClick = reconnect, enabled = !chat.busy) { Text("Reconnect", color = c.textLinkForeground) }
                    }
                } else {
                    Spacer(Modifier.height(14.dp))
                    val withCode = chat.source?.original?.isNotEmpty() == true
                    val suggestions = if (withCode) listOf(
                        "Explain" to "Explain this code step by step.",
                        "Find a bug" to "Look for a bug and suggest a small fix.",
                        "Refactor" to "Refactor this code for readability. Keep its behavior.",
                    ) else listOf(
                        "Plan a change" to "Help me plan a small change to ",
                        "Write a function" to "Write a function that ",
                    )
                    suggestions.forEachIndexed { i, (name, prompt) ->
                        TextButton(onClick = { chat.draft = prompt; chat.editing = withCode && i == 2 }) {
                            Text(name, color = c.textLinkForeground)
                        }
                    }
                }
            }
            itemsIndexed(chat.turns) { i, turn -> ChatTurn(i % 2 == 0, turn, state) }
            if (hasDraft) {
                item { ChatTurn(true, chat.pending.orEmpty(), state) }
                item { ChatTurn(false, chat.partial.ifBlank { "Generating…" }, state) }
            }
        }
        if (!follow && !dragging && list.canScrollForward) {
            SmallFloatingActionButton(
                onClick = { follow = true },
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 12.dp),
                containerColor = c.buttonBackground, contentColor = c.buttonForeground,
            ) { Icon(Icons.Filled.ArrowDownward, "Latest reply") }
        }
    }
}

@Composable
private fun ChatTurn(user: Boolean, text: String, state: WorkbenchState) {
    val c = LocalWorkbenchColors.current
    Column(
        Modifier.fillMaxWidth().then(if (user) Modifier.background(c.sideBarBackground, RoundedCornerShape(14.dp))
            .padding(12.dp) else Modifier),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(if (user) "You" else "Lomio", color = c.textLinkForeground, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        if (user) {
            var expanded by remember(text) { mutableStateOf(false) }
            val long = text.length > 350 || text.count { it == '\n' } > 7
            SelectionContainer {
                Text(
                    text, color = c.editorForeground, fontSize = 15.sp, lineHeight = 22.sp,
                    maxLines = if (expanded) Int.MAX_VALUE else 7, overflow = TextOverflow.Ellipsis,
                )
            }
            if (long) TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Collapse" else "Show full prompt", color = c.textLinkForeground) }
        } else {
            // Render fenced code as selectable, wrapping text. No WebView or external link resolution.
            val parts = remember(text) { replySections(text) }
            parts.forEach { part ->
                if (part.language != null) {
                    ChatCode(part.text, part.language.take(24).ifBlank { "Code" }) { state.setClipboard(part.text) }
                } else {
                    val body = remember(part.text, c) { formatExplanation(part.text.trim(), c.textLinkForeground) }
                    SelectionContainer { Text(body, color = c.editorForeground, fontSize = 15.sp, lineHeight = 23.sp) }
                }
            }
        }
    }
}

@Composable
private fun ChatCode(
    text: String, label: String, language: String = label, change: IntRange? = null,
    removed: Boolean = false, copy: (() -> Unit)? = null,
) {
    val c = LocalWorkbenchColors.current
    val accent = when {
        change == null -> c.descriptionForeground
        removed -> c.color("gitDecoration.deletedResourceForeground", Color(0xFFE06958))
        else -> c.color("gitDecoration.addedResourceForeground", Color(0xFF62BA81))
    }
    Column(Modifier.fillMaxWidth().background(c.panelBackground, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = readableOn(accent, c.panelBackground), fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
            if (copy != null) TextButton(onClick = copy) { Text("Copy", color = c.textLinkForeground) }
        }
        SelectionContainer {
            HighlightedCode(text, language, change, accent)
        }
    }
}

@Composable
private fun ChatComposer(state: WorkbenchState) {
    val c = LocalWorkbenchColors.current
    val chat = state.assistant
    val target = chat.source
    var picker by remember { mutableStateOf(false) }
    var inspecting by remember { mutableStateOf(false) }
    val generating = chat.operation == Wire.ASK
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    Column(Modifier.fillMaxWidth().background(c.sideBarBackground).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            listOf("Ask", "Edit").forEachIndexed { index, label ->
                val edit = index == 1
                FilterChip(
                    selected = chat.editing == edit, onClick = { chat.editing = edit },
                    enabled = (target != null || !edit) && !chat.busy,
                    label = { Text(label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = c.buttonBackground, selectedLabelColor = c.buttonForeground, labelColor = c.inputForeground,
                    ),
                )
                Spacer(Modifier.width(4.dp))
            }
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f)) {
                Row(
                    Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = !chat.busy) { picker = true }
                        .heightIn(min = 44.dp).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        target?.label ?: "Attach code", color = c.textLinkForeground, fontSize = 13.sp,
                        modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp), tint = c.textLinkForeground)
                }
                DropdownMenu(expanded = picker, onDismissRequest = { picker = false }) {
                    if (target != null && target.original.isNotEmpty()) {
                        DropdownMenuItem(text = { Text("Preview attached code") }, onClick = { picker = false; inspecting = true })
                    }
                    for ((label, whole) in listOf("Selection or cursor" to false, "Attach current file" to true)) {
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                picker = false
                                val selection = state.captureCode(whole)
                                if (selection == null) chat.notice = "Open a file and select up to 12,000 characters."
                                else {
                                    chat.source = selection
                                    chat.notice = null
                                    if (whole) inspecting = true
                                }
                            },
                        )
                    }
                }
            }
            if (target != null) {
                BarIcon(Icons.Default.Close, "Remove code", c.descriptionForeground, enabled = !chat.busy) {
                    chat.source = null
                    chat.editing = false
                }
            }
        }
        if (chat.editing) {
            Text(
                if (target?.range?.isEmpty == true) "Preview an insertion at the cursor" else "Preview a replacement before applying",
                fontSize = 12.sp, lineHeight = 16.sp, color = c.descriptionForeground,
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = chat.draft, onValueChange = { if (it.length <= 12_000) chat.draft = it },
                readOnly = chat.busy, maxLines = 4, modifier = Modifier.weight(1f).testTag("assistant-prompt"),
                shape = RoundedCornerShape(16.dp),
                placeholder = { Text(if (chat.editing) "Describe the change" else "Ask about code", color = readableOn(c.descriptionForeground, c.inputBackground)) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = c.inputForeground, unfocusedTextColor = c.inputForeground,
                    focusedBorderColor = c.focusBorder, unfocusedBorderColor = c.inputBorder,
                    focusedContainerColor = c.inputBackground, unfocusedContainerColor = c.inputBackground,
                ),
            )
            Spacer(Modifier.width(8.dp))
            val enabled = generating || (!chat.busy && chat.draft.isNotBlank())
            FilledIconButton(
                onClick = {
                    if (generating) chat.stop()
                    else {
                        chat.send(state)
                        if (chat.busy) {
                            // The read-only transition can otherwise reopen the IME over long replies.
                            focus.clearFocus()
                            keyboard?.hide()
                        }
                    }
                }, enabled = enabled,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = c.buttonBackground, contentColor = c.buttonForeground),
            ) {
                Icon(if (generating) Icons.Filled.Stop else Icons.AutoMirrored.Filled.Send, if (generating) "Stop response" else "Send locally")
            }
        }
    }
    if (inspecting && target != null) {
        AlertDialog(
            onDismissRequest = { inspecting = false },
            title = { Text(target.label) },
            text = {
                SelectionContainer {
                    Text(target.original, fontFamily = JetBrainsMonoFontFamily, fontSize = 13.sp,
                        modifier = Modifier.verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = { TextButton(onClick = { inspecting = false }) { Text("Keep attached") } },
            dismissButton = { TextButton(onClick = {
                chat.source = null; chat.editing = false; inspecting = false
            }) { Text("Remove") } },
        )
    }
}

@Composable
private fun ColumnScope.ReviewCodeChange(state: WorkbenchState, change: ChatEdit, back: () -> Unit) {
    val c = LocalWorkbenchColors.current
    var stale by remember { mutableStateOf(!change.target.current(state)) }
    Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        BarIcon(Icons.AutoMirrored.Filled.ArrowBack, "Back to chat", c.inputForeground, onClick = back)
        Text("Review changes", color = c.editorForeground, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
    }
    Column(
        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(change.target.label, color = c.textLinkForeground, fontSize = 14.sp)
        val original = change.target.original
        if (!change.target.range.isEmpty) {
            ChatCode(original, "Before", change.target.language, changedRange(original, change.replacement), removed = true)
        }
        ChatCode(change.replacement, if (change.target.range.isEmpty) "Insert" else "After",
            change.target.language, changedRange(change.replacement, original))
    }
    Text(
        if (stale) "The editor changed. Ask again with a fresh selection." else "Applies one undoable edit. Save the file when ready.",
        color = c.descriptionForeground, fontSize = 13.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
    Button(
        enabled = !stale, onClick = {
            if (state.applyChatEdit(change)) {
                state.assistant.applied()
            } else stale = true
        },
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = c.buttonBackground, contentColor = c.buttonForeground),
    ) { Text("Apply change") }
}
