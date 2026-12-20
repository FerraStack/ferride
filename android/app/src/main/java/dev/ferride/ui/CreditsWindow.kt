// SPDX-License-Identifier: Apache-2.0
package dev.ferride.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.BuildConfig
import dev.ferride.theme.LocalWorkbenchColors

@Composable
internal fun CreditsWindow(close: () -> Unit) {
    val context = LocalContext.current
    val c = LocalWorkbenchColors.current
    var document by rememberSaveable { mutableStateOf<String?>(null) }
    var libraries by rememberSaveable { mutableStateOf(false) }
    val sections = remember {
        mapOf(
            "App, icons and contributors" to "Ferride.txt",
            "JetBrains Mono" to "JetBrainsMono-OFL.txt",
            "Apache License 2.0" to "Apache-2.0.txt",
        )
    }
    fun back() {
        if (document != null) document = null else close()
    }
    ToolWindow(::back) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BarIcon(Icons.AutoMirrored.Filled.ArrowBack, "Back", c.editorForeground, size = 48.dp, onClick = ::back)
            Text(document ?: "Credits and licenses", color = c.editorForeground, fontWeight = FontWeight.SemiBold)
        }
        HorizontalDivider(color = c.panelBorder)
        val file = document?.let { sections[it] }
        if (file == null) {
            val link = readableOn(c.textLinkForeground, c.editorBackground)
            LazyColumn(contentPadding = PaddingValues(16.dp)) {
                item {
                    Text("Ferride ${BuildConfig.VERSION_NAME}", color = c.editorForeground, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text("© 2026 FerraStack contributors", color = readableOn(c.descriptionForeground, c.editorBackground))
                    Spacer(Modifier.height(16.dp))
                }
                items(sections.keys.toList()) { title ->
                    TextButton(onClick = { document = title }, modifier = Modifier.fillMaxWidth()) {
                        Text(title, color = link, modifier = Modifier.fillMaxWidth())
                    }
                }
                item {
                    TextButton(onClick = { libraries = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("Rust components and sources", color = link, modifier = Modifier.fillMaxWidth())
                    }
                }
                item {
                    Text(
                        "For a downloaded extension, open Extensions → Installed and choose its license.",
                        color = readableOn(c.descriptionForeground, c.editorBackground), fontSize = 14.sp, lineHeight = 20.sp,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            }
        } else {
            val blocks = remember(file) {
                context.assets.open("licenses/$file").bufferedReader().use { it.readText() }.split("\n\n")
            }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(blocks) { paragraph ->
                    SelectionContainer { Text(paragraph, color = c.editorForeground, fontSize = 14.sp, lineHeight = 20.sp) }
                }
            }
        }
        if (libraries) {
            MaterialTheme(colorScheme = if (c.editorBackground.luminance() < .5f) darkColorScheme() else lightColorScheme()) {
                RustLicenseDialog { libraries = false }
            }
        }
    }
}
