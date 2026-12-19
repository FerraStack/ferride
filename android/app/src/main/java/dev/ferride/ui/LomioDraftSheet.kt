package dev.ferride.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.BuildConfig
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.WorkbenchState

internal fun lomioIntent(draft: String, debug: Boolean): Intent = Intent(Intent.ACTION_SEND)
    .setPackage(if (debug) "dev.lomio.debug" else "dev.lomio")
    .setType("text/plain")
    .putExtra(Intent.EXTRA_TEXT, draft)

private fun Context.openLomio(draft: String): Boolean {
    // Keep the two debug APKs usable together without exposing release selections to a debug app.
    val targets = if (BuildConfig.DEBUG) listOf(true, false) else listOf(false)
    for (debug in targets) {
        try {
            startActivity(lomioIntent(draft, debug))
            return true
        } catch (_: ActivityNotFoundException) {
            continue
        } catch (_: SecurityException) {
            return false
        }
    }
    return false
}

/** Preview exactly what will be put into a new, unsent chat. No file, URI, path or clipboard data. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LomioDraftSheet(state: WorkbenchState, draft: String) {
    val context = LocalContext.current
    val c = LocalWorkbenchColors.current
    val dismiss = { state.explanationDraft = null }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.quickInputBackground,
        contentColor = c.inputForeground,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Explain with Lomio", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                BarIcon(Icons.Default.Close, "Cancel explanation", c.inputForeground, size = 48.dp, onClick = dismiss)
            }
            Text("Only the text below will open in a new chat. You can edit it before sending.", fontSize = 14.sp, lineHeight = 20.sp)
            Text(
                draft, fontFamily = JetBrainsMonoFontFamily, fontSize = 13.sp, lineHeight = 19.sp,
                modifier = Modifier.fillMaxWidth().heightIn(max = 250.dp).background(c.editorBackground, RoundedCornerShape(12.dp))
                    .verticalScroll(rememberScrollState()).padding(14.dp),
                color = c.editorForeground,
            )
            androidx.compose.material3.OutlinedButton(
                onClick = { dismiss(); state.assistant.open(state, explain = true) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("Chat or edit in Ferride", color = c.textLinkForeground) }
            Button(
                onClick = {
                    if (!context.openLomio(draft)) state.message = "Could not open Lomio. Check that it is installed."
                    dismiss()
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = c.buttonBackground, contentColor = c.buttonForeground),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("Open draft in Lomio") }
        }
    }
}
