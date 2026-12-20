package dev.ferride.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ferride.theme.LocalWorkbenchColors

/**
 * A diff may arrive while the sheet is opening. Establish its viewport on the first
 * measure so the expanded anchor doesn't stay at the loading message's height.
 * The body can scroll, the action remains visible, and height() still respects the
 * available space above system bars and the IME. Local-only previews wrap their content.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReviewSheet(
    tag: String,
    dismiss: () -> Unit,
    reservedHeight: Dp?,
    actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalWorkbenchColors.current
    val viewport = if (reservedHeight == null) Modifier else {
        Modifier.height(reservedHeight * LocalDensity.current.fontScale.coerceIn(1f, 1.5f))
    }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.quickInputBackground,
        contentColor = c.inputForeground,
        modifier = Modifier.testTag(tag),
    ) {
        Column(
            Modifier.fillMaxWidth().then(viewport).padding(start = 16.dp, end = 16.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = reservedHeight != null).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
            actions()
        }
    }
}
