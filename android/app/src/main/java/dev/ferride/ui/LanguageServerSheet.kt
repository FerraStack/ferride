package dev.ferride.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.core.FerruxStatus
import dev.ferride.core.WorkspaceKind
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.LanguageInfo
import dev.ferride.workbench.PanelTab
import dev.ferride.workbench.LspServerStatus
import dev.ferride.workbench.WorkbenchState

/** Static instructions only. No user-entered argument is interpolated into a shell command. */
internal fun serverInstallCommand(id: String): String? {
    val packages = when (id) {
        "python" -> return "pkg update && pkg install python python-pip && " +
            "python -m pip install --only-binary=:all: jedi-language-server==0.47.0"
        "typescript", "typescriptreact", "javascript" -> "typescript@5.9.3 typescript-language-server@6.1.0"
        "html", "css", "json" -> "vscode-langservers-extracted@4.10.0"
        "yaml" -> "yaml-language-server@2.0.0"
        "shellscript" -> "bash-language-server@5.8.1"
        else -> return null
    }
    return "npm install --prefix \"\$PREFIX\" -g --ignore-scripts --no-audit --no-fund $packages"
}

@Composable
internal fun LanguageServerSheet(state: WorkbenchState, language: LanguageInfo, dismiss: () -> Unit) {
    val c = LocalWorkbenchColors.current
    // Use the host's URI handler. A modal creates a separate window with its own defaults.
    val opener = LocalUriHandler.current
    val id = language.id
    val saved = state.settings.lspServers[id]
    val initial = saved ?: language.serverCommands.first()
    var automatic by remember(id) { mutableStateOf(saved == null) }
    var program by remember(id) { mutableStateOf(initial.first()) }
    var arguments by remember(id) { mutableStateOf(initial.drop(1).joinToString("\n")) }
    var failure by remember(id) { mutableStateOf<String?>(null) }
    val valid = automatic || (program.isNotBlank() && program.none { it in "\r\n\u0000" } &&
        '\u0000' !in arguments && arguments.lineSequence().count() <= 64)
    val status = state.lsp.statusForLanguage(id)
    val custom = if (automatic) null else listOf(program.trim()) + arguments.lines().filter { it.isNotBlank() }

    fun apply() {
        state.updateSettings { settings ->
            val next = settings.lspServers.toMutableMap()
            if (custom == null) next.remove(id) else next[id] = custom
            settings.copy(lspServers = next)
        }
        if (state.settings.lspServers[id] == custom) dismiss()
        else failure = state.message ?: "Could not save the command"
    }

    ReviewSheet(
        tag = "language-server-settings", dismiss = dismiss, reservedHeight = 544.dp,
        actions = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = dismiss) { Text("Cancel", color = c.inputForeground) }
                Button(onClick = ::apply, enabled = valid, colors = ButtonDefaults.buttonColors(
                    containerColor = c.buttonBackground, contentColor = c.buttonForeground,
                )) { Text("Save") }
            }
        },
    ) {
        Text("${language.name} language server", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        val note = when {
            !state.settings.lspEnabled -> "Enable LSP in Settings to start a server."
            state.ferrux == FerruxStatus.NotPaired && android.os.Build.VERSION.SDK_INT < 31 ->
                "The GitHub builds need Android 12 or newer to connect to Ferrux. On Android 11 both apps need the same signing key."
            state.ferrux == FerruxStatus.NotPaired -> "Access denied. Check that Ferride and Ferrux come from the same distribution."
            state.ferrux !is FerruxStatus.Ready -> "Connect Ferrux to run a server. You can configure the command now."
            status is LspServerStatus.Unavailable -> status.reason
            status is LspServerStatus.Ready -> "Connected to ${status.serverName}"
            status is LspServerStatus.Starting -> "Starting the server…"
            else -> "Open a ${language.name} file or press Start in Languages to check the server."
        }
        SelectionContainer {
            Text(note, color = if (status is LspServerStatus.Unavailable) c.errorForeground else c.descriptionForeground, fontSize = 13.sp)
        }
        if (state.backend.kind != WorkspaceKind.FERRUX) {
            Text("Use Ferrux Home for project-wide analysis. Android limits access to other apps’ files.", fontSize = 13.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Try defaults in order", Modifier.weight(1f), fontWeight = FontWeight.Medium)
            Switch(checked = automatic, onCheckedChange = { automatic = it }, modifier = Modifier.testTag("lsp-automatic"))
        }
        for (command in language.serverCommands) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SelectionContainer(Modifier.weight(1f)) {
                    Text(command.joinToString(" "), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                }
                TextButton(onClick = {
                    program = command.first()
                    arguments = command.drop(1).joinToString("\n")
                    automatic = false
                }) { Text("Use", color = c.textLinkForeground) }
            }
        }
        if (!automatic) {
            val colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = c.inputForeground, unfocusedTextColor = c.inputForeground,
                focusedBorderColor = c.focusBorder, unfocusedBorderColor = c.inputBorder,
                focusedContainerColor = c.inputBackground, unfocusedContainerColor = c.inputBackground,
                focusedLabelColor = c.textLinkForeground, unfocusedLabelColor = c.descriptionForeground,
            )
            OutlinedTextField(
                program, { if (it.length <= 2048) program = it }, singleLine = true, colors = colors,
                label = { Text("Executable or absolute path") }, isError = !valid,
                modifier = Modifier.fillMaxWidth().testTag("lsp-program"),
            )
            OutlinedTextField(
                arguments, { if (it.length <= 8192) arguments = it }, minLines = 2, maxLines = 5, colors = colors,
                label = { Text("Arguments, one per line") }, modifier = Modifier.fillMaxWidth().testTag("lsp-arguments"),
            )
            Text("Use a trusted stdio server. Saving can start it for open files. Each line is passed literally, without shell expansion.", fontSize = 13.sp)
        }
        Text("Installation in Ferrux", fontWeight = FontWeight.Medium)
        SelectionContainer {
            Text(
                when (id) {
                    "python" -> "The command below installs Jedi using Python wheels. Other servers may need Node.js or native build tools."
                    "typescript", "typescriptreact", "javascript" -> "Requires a working Node.js installation with TypeScript and typescript-language-server or @vtsls/language-server."
                    "html", "css", "json" -> "These servers come from vscode-langservers-extracted and require Node.js."
                    "yaml", "shellscript" -> "Requires Node.js and the ${language.server} package."
                    "sql", "toml" -> "Build ${language.server} for your phone on Linux, then install it in Ferrux. The guide includes commands for ARM64 and x86_64."
                    "java" -> "Requires Eclipse JDT LS and a compatible JDK. JDT LS 1.64 requires JDK 25."
                    "kotlin" -> "Install kotlin-language-server with a compatible JDK. Version 1.3.13 works with JDK 21."
                    else -> "Install a ${language.server} build for Android and your CPU. The executable must be on PATH or configured above."
                }, fontSize = 13.sp, lineHeight = 19.sp,
            )
        }
        val command = serverInstallCommand(id)
        if (command != null) {
            var copied by remember(id) { mutableStateOf(false) }
            if (id != "python") {
                Text("Check node -v and npm -v in Ferrux first. Some package repositories omit Node.js.",
                    fontSize = 12.sp, color = c.descriptionForeground)
            }
            SelectionContainer {
                Text(command, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
            }
            TextButton(onClick = {
                state.setClipboard(command)
                copied = true
            }, modifier = Modifier.testTag("copy-server-setup")) {
                Text(if (copied) "Copied" else "Copy setup command", color = c.textLinkForeground)
            }
            Text("Review and paste it in the terminal, then restart the server in Languages.",
                fontSize = 12.sp, color = c.descriptionForeground)
        }
        if (id == "sql" || id == "toml") {
            val guide = "https://github.com/FerraStack/ferride/blob/main/docs/LOCAL-CODING.md" +
                "#building-sql-and-toml-servers-for-ferrux"
            var showLink by remember(id) { mutableStateOf(false) }
            var copied by remember(id) { mutableStateOf(false) }
            TextButton(onClick = {
                if (showLink) {
                    state.setClipboard(guide)
                    copied = true
                } else {
                    runCatching { opener.openUri(guide) }.onFailure { showLink = true }
                }
            }, modifier = Modifier.testTag("native-server-guide")) {
                val label = when {
                    copied -> "Copied"
                    showLink -> "Copy guide link"
                    else -> "Android build guide on GitHub"
                }
                Text(label, color = c.textLinkForeground)
            }
            if (showLink) SelectionContainer { Text(guide, fontSize = 13.sp, color = c.descriptionForeground) }
        }
        if (state.ferrux is FerruxStatus.Ready && custom == saved) {
            TextButton(onClick = {
                dismiss()
                if (!state.sideBarDocked) state.sideBarVisible = false
                if (!state.panelVisible || state.panelTab != PanelTab.Terminal) state.showPanel(PanelTab.Terminal)
            }) { Text("Open terminal", color = c.textLinkForeground) }
        }
        Text("Use trusted projects and servers. A language server can run project scripts in Ferrux. Packages vary by device and repository.", fontSize = 12.sp, color = c.descriptionForeground)
        failure?.let { Text(it, color = c.errorForeground) }
    }
}
