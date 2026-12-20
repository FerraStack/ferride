// SPDX-License-Identifier: Apache-2.0
package dev.ferride.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.ProjectCommands
import dev.ferride.workbench.ProjectPosition
import dev.ferride.workbench.WorkbenchState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TerminalToolsSheet(state: WorkbenchState, dismiss: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val root = state.backend.root
    val session = state.terminalSession
    val attached = session != null && state.terminalRoot == root
    val live = attached && state.terminalExitCode == null && state.terminalError == null
    var line by remember(root) { mutableStateOf("") }
    var error by remember(root) { mutableStateOf<String?>(null) }
    var stored by remember(root) { mutableStateOf<List<String>?>(null) }
    var saving by remember(root) { mutableStateOf(false) }
    var locations by remember(root, session) { mutableStateOf(emptyList<ProjectPosition>()) }
    val store = remember(root) { ProjectCommands(File(app.noBackupFilesDir, "terminal-commands"), root) }
    LaunchedEffect(store) {
        withContext(Dispatchers.IO) { runCatching { store.read() } }
            .onSuccess { stored = it }
            .onFailure { error = "Could not read saved commands." }
    }
    LaunchedEffect(root, session, attached) {
        if (attached && session != null) {
            locations = withContext(Dispatchers.IO) {
                val text = runCatching { session.screenText() }.getOrNull().orEmpty()
                ProjectPosition.visible(text, root)
            }
        }
    }
    fun save(commands: List<String>) {
        if (saving || stored == null) return
        saving = true
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { store.write(commands) } }
                .onSuccess { stored = commands; error = null }
                .onFailure { error = "Could not update saved commands." }
            saving = false
        }
    }

    val valid = ProjectCommands.valid(line)
    val commands = stored.orEmpty()
    ReviewSheet(
        tag = "terminal-tools", dismiss = dismiss, reservedHeight = 520.dp,
        actions = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = dismiss) { Text("Close", color = c.inputForeground) }
                Button(
                    onClick = {
                        if (session != null && state.pasteProjectCommand(session, line)) dismiss()
                        else error = "The terminal changed. Check the session and try again."
                    },
                    enabled = live && valid && !saving,
                    colors = ButtonDefaults.buttonColors(containerColor = c.buttonBackground, contentColor = c.buttonForeground),
                ) { Text("Paste into terminal") }
            }
        },
    ) {
        Text("Terminal Tools", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        Text(root, fontFamily = FontFamily.Monospace, color = c.descriptionForeground, fontSize = 12.sp)
        val note = when {
            state.terminalStarting -> "Starting the shell…"
            session != null && !attached -> "This terminal started in a different folder. Finish your work there before restarting the terminal."
            !live -> "Start or restart the terminal for this project to paste a command."
            else -> "Paste sends one line to the active program without Enter. Check the prompt and current folder first."
        }
        Text(note, fontSize = 13.sp, lineHeight = 18.sp)
        if (locations.isNotEmpty() && session != null && attached) {
            Text("Locations on screen", fontWeight = FontWeight.SemiBold)
            locations.forEach { point ->
                Text(
                    point.label, color = c.textLinkForeground, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                    modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) {
                        state.navigation.openTerminalLocation(session, point)
                        state.panelVisible = false
                        dismiss()
                    }.padding(vertical = 12.dp),
                )
            }
        }
        Text("Project commands", fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = line,
            onValueChange = { line = it },
            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
            label = { Text("Command") },
            minLines = 1, maxLines = 5,
            isError = line.isNotEmpty() && !valid,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = c.inputForeground, unfocusedTextColor = c.inputForeground,
                focusedBorderColor = c.focusBorder, unfocusedBorderColor = c.inputBorder,
                focusedContainerColor = c.inputBackground, unfocusedContainerColor = c.inputBackground,
                focusedLabelColor = c.textLinkForeground, unfocusedLabelColor = c.descriptionForeground,
            ),
            modifier = Modifier.fillMaxWidth().testTag("terminal-command"),
        )
        if (line.isNotEmpty() && !valid) {
            Text("Use one line of up to 1,024 characters without control codes.", fontSize = 13.sp)
        }
        error?.let { Text(it, fontSize = 13.sp) }
        Text(
            if (commands.size >= ProjectCommands.LIMIT) "Remove a command to save another."
            else "Saved on this device for this folder. Avoid saving passwords or tokens.",
            color = c.descriptionForeground, fontSize = 12.sp,
        )
        TextButton(
            onClick = { save(listOf(line) + commands) },
            enabled = valid && line !in commands && commands.size < ProjectCommands.LIMIT && stored != null && !saving,
            colors = ButtonDefaults.textButtonColors(contentColor = c.textLinkForeground),
        ) { Text(if (line in commands) "Saved" else "Save command") }
        for (item in commands) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item, fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = c.textLinkForeground,
                    modifier = Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Review command") {
                        line = item
                    }.padding(vertical = 12.dp),
                )
                TextButton(enabled = !saving, onClick = { save(commands - item) }) {
                    Text("Remove", color = c.descriptionForeground)
                }
            }
        }
    }
}
