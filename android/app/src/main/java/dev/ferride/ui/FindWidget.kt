package dev.ferride.ui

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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
    /** Overrides the detected keyboard state (tests, where the window has no real IME insets). */
    imeVisible: Boolean? = null,
) {
    val c = LocalWorkbenchColors.current
    val f = state.find
    // The caller keeps 14 dp to the editor's right edge. On a narrow window (or at a large font, where the
    // single row would not fit either) the controls move under the field and wrap instead of squeezing it.
    val compact = maxWidth - 14.dp < FIND_WIDE_MIN_WIDTH || LocalDensity.current.fontScale > 1.15f
    // The compact and wide layouts compose their own text fields, so what makes a field "the same one"
    // (selection, focus, the IME) lives here, above the branch, and is restored when the branch switches.
    val findSession = remember { FieldSession() }
    val replaceSession = remember { FieldSession() }
    var focused by remember { mutableStateOf<FieldSession?>(null) }
    val compactNow by rememberUpdatedState(compact)
    val keyboard = LocalSoftwareKeyboardController.current
    // Whether the keyboard was up while the current layout was stable. A layout switch re-creates the focused
    // field and the IME may hide on its own while that happens, so the value is only refreshed in a stable layout.
    val imeNow = imeVisible ?: WindowInsets.isImeVisible
    val ime = remember { ImeMemory() }
    SideEffect {
        if (ime.compact == null || ime.compact == compact) {
            ime.visible = imeNow
            ime.compact = compact
        }
    }
    fun track(session: FieldSession, branchCompact: Boolean): (Boolean) -> Unit = { gained ->
        // A field leaving composition because the layout switched also reports a lost focus; that one is not the user's choice.
        if (gained) focused = session else if (focused === session && branchCompact == compactNow) focused = null
    }
    LaunchedEffect(compact) {
        focused?.let {
            val wasUp = ime.visible
            runCatching { it.requester.requestFocus() }
            // Focus and selection come back; the keyboard only if it was up. A keyboard the user dismissed with Back
            // stays dismissed (focusing a text field would otherwise raise it again).
            if (wasUp) keyboard?.show() else keyboard?.hide()
        }
        ime.compact = compact
    }
    Row(
        modifier
            .widthIn(max = minOf(440.dp, maxWidth - 12.dp))
            .shadow(8.dp, RoundedCornerShape(4.dp))
            .background(c.quickInputBackground, RoundedCornerShape(4.dp))
            .border(1.dp, c.panelBorder, RoundedCornerShape(4.dp))
            .padding(4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        BarIcon(
            if (f.replaceVisible) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight,
            "Toggle Replace",
            c.inputForeground,
            size = 28.dp,
            iconSize = 16.dp,
        ) { f.replaceVisible = !f.replaceVisible }
        if (compact) {
            Column(Modifier.weight(1f)) {
                FindField(f.query, "Find", findSession, track(findSession, true), Modifier.fillMaxWidth(), onSearch = { state.findNext() }, fill = true) {
                    f.query = it
                    f.current = -1
                }
                FlowRow(
                    Modifier.fillMaxWidth().testTag("find-controls"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) { FindControls(state, matchCount) }
                if (f.replaceVisible) {
                    Spacer(Modifier.height(4.dp))
                    FindField(f.replacement, "Replace", replaceSession, track(replaceSession, true), Modifier.fillMaxWidth(), onSearch = { state.replaceCurrent() }, fill = true) {
                        f.replacement = it
                    }
                    FlowRow(
                        Modifier.fillMaxWidth().testTag("replace-actions"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextAction("Replace") { state.replaceCurrent() }
                        TextAction("All") { state.replaceAll() }
                    }
                }
            }
        } else {
            Column(Modifier.weight(1f, fill = false)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FindField(
                        f.query,
                        "Find",
                        findSession,
                        track(findSession, false),
                        Modifier.weight(1f, fill = false).widthIn(min = 120.dp, max = 220.dp),
                        onSearch = { state.findNext() },
                    ) {
                        f.query = it
                        f.current = -1
                    }
                    FindControls(state, matchCount)
                }
                if (f.replaceVisible) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FindField(
                            f.replacement,
                            "Replace",
                            replaceSession,
                            track(replaceSession, false),
                            Modifier.weight(1f, fill = false).widthIn(min = 120.dp, max = 220.dp),
                            onSearch = { state.replaceCurrent() },
                        ) {
                            f.replacement = it
                        }
                        TextAction("Replace") { state.replaceCurrent() }
                        TextAction("All") { state.replaceAll() }
                    }
                }
            }
        }
    }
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
    onFocus: (Boolean) -> Unit,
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
                .semantics { contentDescription = placeholder }
                .focusRequester(session.requester)
                .onFocusChanged { onFocus(it.isFocused) },
        )
    }
}

/** The keyboard state remembered for the layout it was taken in ([compact] is null until the first composition). */
private class ImeMemory {
    var visible = false
    var compact: Boolean? = null
}

/** A Find or Replace field's selection and focus handle, kept while the layout around it changes. */
private class FieldSession {
    var value by mutableStateOf(TextFieldValue())
    val requester = FocusRequester()
}

@Composable
private fun FindToggle(label: String, description: String, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalWorkbenchColors.current
    Box(
        Modifier.padding(start = 2.dp).width(26.dp).height(26.dp)
            .background(if (on) c.listActiveSelectionBackground else c.quickInputBackground, RoundedCornerShape(3.dp))
            .border(1.dp, if (on) c.focusBorder else c.quickInputBackground, RoundedCornerShape(3.dp))
            .clickable(onClickLabel = description) { onChange(!on) },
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
