package dev.ferride.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.WorkbenchState

/** Below this much room beside the editor edge the controls no longer fit on one row with a usable field. */
internal val FIND_WIDE_MIN_WIDTH = 420.dp

/** VS Code's find/replace widget, anchored to the editor's top-right corner. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FindWidget(
    state: WorkbenchState,
    matchCount: Int,
    maxWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val c = LocalWorkbenchColors.current
    val f = state.find
    // The caller keeps 14 dp to the editor's right edge. On a narrow window (or at a large font, where the
    // single row would not fit either) the controls move under the field and wrap instead of squeezing it.
    val compact = maxWidth - 14.dp < FIND_WIDE_MIN_WIDTH || LocalDensity.current.fontScale > 1.15f
    // Both layouts share one tree: the two fields sit at the same place in the composition whichever way the window
    // is sized, so crossing the breakpoint (a rotation) keeps the very same text field nodes. Focus, the IME
    // connection and the selection are never torn down and restored; only the controls around the fields move.
    val findSession = remember { FieldSession() }
    val replaceSession = remember { FieldSession() }
    val widgetShape = RoundedCornerShape(8.dp)
    Row(
        modifier
            .widthIn(max = minOf(440.dp, maxWidth - 12.dp))
            .shadow(12.dp, widgetShape, ambientColor = c.widgetShadow, spotColor = c.widgetShadow)
            .background(c.quickInputBackground, widgetShape)
            .border(1.dp, c.panelBorder, widgetShape)
            .padding(6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        BarIcon(
            if (f.replaceVisible) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            "Toggle Replace",
            c.inputForeground,
            size = 28.dp,
            iconSize = 16.dp,
        ) { f.replaceVisible = !f.replaceVisible }
        Column(if (compact) Modifier.weight(1f) else Modifier.weight(1f, fill = false)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FindField(
                    f.query,
                    "Find",
                    findSession,
                    if (compact) Modifier.fillMaxWidth() else Modifier.weight(1f, fill = false).widthIn(min = 120.dp, max = 220.dp),
                    onSearch = { state.findNext() },
                    fill = compact,
                ) {
                    f.query = it
                    f.current = -1
                }
                if (!compact) FindControls(state, matchCount)
            }
            if (compact) {
                FlowRow(
                    Modifier.fillMaxWidth().testTag("find-controls"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) { FindControls(state, matchCount) }
            }
            AnimatedVisibility(
                visible = f.replaceVisible,
                enter = expandVertically(tween(140)) + fadeIn(tween(130)),
                exit = shrinkVertically(tween(110)) + fadeOut(tween(100)),
            ) {
                Column {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FindField(
                            f.replacement,
                            "Replace",
                            replaceSession,
                            if (compact) Modifier.fillMaxWidth() else Modifier.weight(1f, fill = false).widthIn(min = 120.dp, max = 220.dp),
                            onSearch = { state.replaceCurrent() },
                            fill = compact,
                        ) {
                            f.replacement = it
                        }
                        if (!compact) ReplaceActions(state)
                    }
                    if (compact) {
                        FlowRow(
                            Modifier.fillMaxWidth().testTag("replace-actions"),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) { ReplaceActions(state) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplaceActions(state: WorkbenchState) {
    TextAction("Replace") { state.replaceCurrent() }
    TextAction("All") { state.replaceAll() }
}

/** Option toggles, the match counter and the previous/next/close buttons. */
@Composable
private fun FindControls(state: WorkbenchState, matchCount: Int) {
    val c = LocalWorkbenchColors.current
    val f = state.find
    FindToggle("Aa", "Match Case", f.caseSensitive) { f.caseSensitive = it; f.current = -1 }
    FindToggle("ab", "Match Whole Word", f.wholeWord) { f.wholeWord = it; f.current = -1 }
    FindToggle(".*", "Use Regular Expression", f.regex) { f.regex = it; f.current = -1 }
    Spacer(Modifier.width(4.dp))
    Text(
        when {
            f.query.isEmpty() -> "No results"
            matchCount == 0 -> "No results"
            f.current >= 0 -> "${f.current + 1} of $matchCount"
            else -> "? of $matchCount"
        },
        color = if (f.query.isNotEmpty() && matchCount == 0) c.errorForeground else c.descriptionForeground,
        fontSize = 12.sp,
        maxLines = 1,
        modifier = Modifier.widthIn(min = 56.dp),
    )
    BarIcon(Icons.Default.ArrowUpward, "Previous Match", c.inputForeground, size = 28.dp, iconSize = 16.dp) {
        state.findNext(backwards = true)
    }
    BarIcon(Icons.Default.ArrowDownward, "Next Match", c.inputForeground, size = 28.dp, iconSize = 16.dp) {
        state.findNext()
    }
    BarIcon(Icons.Default.Close, "Close Find", c.inputForeground, size = 28.dp, iconSize = 16.dp) { state.closeFind() }
}

/** The caller sizes the field's width; it grows in height with a larger font instead of clipping its text. */
@Composable
private fun FindField(
    value: String,
    placeholder: String,
    session: FieldSession,
    modifier: Modifier,
    onSearch: () -> Unit,
    fill: Boolean = false,
    onChange: (String) -> Unit,
) {
    val c = LocalWorkbenchColors.current
    Box(
        modifier.heightIn(min = 28.dp)
            .background(c.inputBackground, RoundedCornerShape(2.dp))
            .border(1.dp, c.inputBorder, RoundedCornerShape(2.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) Text(placeholder, color = c.descriptionForeground, fontSize = 13.sp)
        // Selection lives in the session; an outside change to the text (Ctrl+F seeding, Replace) wins.
        val shown = if (session.value.text == value) session.value else TextFieldValue(value, TextRange(value.length))
        BasicTextField(
            value = shown,
            onValueChange = {
                session.value = it
                if (it.text != value) onChange(it.text)
            },
            singleLine = true,
            textStyle = TextStyle(color = c.inputForeground, fontSize = 13.sp),
            cursorBrush = SolidColor(c.editorCursor),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            // The keyboard's action key does what Enter does in VS Code (next match / replace);
            // it used to do nothing.
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier = (if (fill) Modifier.fillMaxWidth() else Modifier)
                .reportsTextInputFocus()
                .semantics { contentDescription = placeholder },
        )
    }
}

/** A Find or Replace field's selection, kept across recompositions of the widget. */
private class FieldSession {
    var value by mutableStateOf(TextFieldValue())
}

@Composable
private fun FindToggle(label: String, description: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalWorkbenchColors.current
    Box(
        // At least the 26 dp chip, and as large as its lettering needs: a larger font made the lettering taller than a fixed box.
        Modifier.padding(start = 2.dp).widthIn(min = 26.dp).heightIn(min = 26.dp)
            .background(if (on) c.listActiveSelectionBackground else c.quickInputBackground, RoundedCornerShape(3.dp))
            .border(1.dp, if (on) c.focusBorder else c.quickInputBackground, RoundedCornerShape(3.dp))
            .clickable(onClickLabel = description) { onChange(!on) }
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = c.inputForeground, fontSize = 11.sp)
    }
}

@Composable
private fun TextAction(label: String, onClick: () -> Unit) {
    val c = LocalWorkbenchColors.current
    Text(
        label,
        color = c.inputForeground,
        fontSize = 12.sp,
        modifier = Modifier.padding(start = 4.dp)
            .background(c.inputBackground, RoundedCornerShape(3.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    )
}
