package dev.ferride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.Diagnostic
import dev.ferride.workbench.EditorTab
import dev.ferride.workbench.FixPreview
import dev.ferride.workbench.WorkbenchState
import dev.ferride.workbench.applyFix
import dev.ferride.workbench.spellingFix

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProblemReviewSheet(
    state: WorkbenchState,
    tab: EditorTab,
    problem: Diagnostic,
    dismiss: () -> Unit,
) {
    val c = LocalWorkbenchColors.current
    val local = remember(tab, problem) { state.spellingFix(tab, problem) }
    var remote by remember(tab, problem) { mutableStateOf<List<FixPreview>?>(null) }
    var selection by remember(tab, problem) { mutableIntStateOf(0) }
    DisposableEffect(tab, problem) {
        val cancel = state.lsp.requestQuickFixes(tab, problem) { remote = it }
        if (cancel == null) remote = emptyList()
        onDispose { cancel?.invoke() }
    }
    // Leave the visible option in place when the server answers.
    val fixes = remember(local, remote) {
        (listOfNotNull(local) + remote.orEmpty()).distinctBy { it.range to it.replacement }
    }
    val preview = fixes.getOrNull(selection)
    val kind = when (problem.severity) {
        1 -> "Error"
        2 -> "Warning"
        else -> "Information"
    }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.quickInputBackground,
        contentColor = c.inputForeground,
        modifier = Modifier.testTag("problem-review"),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (preview == null) kind else "Quick fix", fontWeight = FontWeight.SemiBold,
                    fontSize = 18.sp, modifier = Modifier.weight(1f),
                )
                BarIcon(Icons.Default.Close, "Close problem", c.inputForeground, size = 48.dp, onClick = dismiss)
            }
            Text(
                listOfNotNull("${tab.name} · ${problem.line + 1}:${problem.startColumn + 1}", problem.source, problem.code)
                    .joinToString(" · "),
                color = c.descriptionForeground, fontSize = 12.sp, fontFamily = JetBrainsMonoFontFamily,
            )
            Text(problem.message, fontSize = 15.sp, lineHeight = 21.sp)
            if (problem.lspContext != null && (remote == null || preview == null)) {
                Text(
                    if (remote == null) "Checking language server…" else "No quick fix available for this problem.",
                    color = c.descriptionForeground, fontSize = 13.sp,
                )
            }
            if (preview != null) {
                if (fixes.size > 1) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Fix ${selection + 1} of ${fixes.size}", fontSize = 13.sp, modifier = Modifier.weight(1f))
                        BarIcon(Icons.Default.KeyboardArrowUp, "Previous fix", c.inputForeground, size = 48.dp, enabled = selection > 0) {
                            selection--
                        }
                        BarIcon(Icons.Default.KeyboardArrowDown, "Next fix", c.inputForeground, size = 48.dp, enabled = selection < fixes.lastIndex) {
                            selection++
                        }
                    }
                }
                Text(preview.title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                preview.position?.let { Text(it, fontFamily = JetBrainsMonoFontFamily, color = c.descriptionForeground, fontSize = 12.sp) }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))) {
                    ChangeText("− ${preview.before}", c.errorSquiggle)
                    ChangeText("+ ${preview.after}", if (c.isDark) Color(0xFF75D99B) else Color(0xFF13753E))
                }
                Button(
                    onClick = {
                        if (!state.applyFix(preview, problem)) {
                            state.message = "The file or diagnostic changed. Review it again."
                        }
                        dismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = c.buttonBackground, contentColor = c.buttonForeground),
                    shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
                ) { Text("Apply fix", modifier = Modifier.padding(vertical = 5.dp)) }
            }
        }
    }
}

@Composable
private fun ChangeText(text: String, color: Color) {
    val c = LocalWorkbenchColors.current
    val surface = color.copy(alpha = 0.09f)
    Text(
        text, fontFamily = JetBrainsMonoFontFamily, fontSize = 14.sp,
        color = readableOn(color, c.quickInputBackground),
        modifier = Modifier.fillMaxWidth().background(surface).padding(horizontal = 14.dp, vertical = 10.dp),
    )
}
