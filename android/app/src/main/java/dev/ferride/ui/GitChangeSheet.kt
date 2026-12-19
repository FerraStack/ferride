package dev.ferride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.core.ScmDiffLine
import dev.ferride.scm.ChangeReview
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.WorkbenchState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GitChangeSheet(state: WorkbenchState, review: ChangeReview) {
    val c = LocalWorkbenchColors.current
    val reviews = state.scm.reviews
    val diff = review.diff
    val hunk = review.hunk
    val file = review.change.path
    val side = if (review.staged) "Index" else "Working tree"
    val openFile = {
        reviews.close()
        state.scm.open(review.change)
    }
    ModalBottomSheet(
        onDismissRequest = reviews::close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.quickInputBackground,
        contentColor = c.inputForeground,
        modifier = Modifier.testTag("git-review"),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Codicons.sourceControl, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Changes · ${file.substringAfterLast('/')}", fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                BarIcon(Codicons.goToFile, "Open file", c.inputForeground, size = 48.dp, onClick = openFile)
                BarIcon(Icons.Default.Close, "Close changes", c.inputForeground, size = 48.dp, onClick = reviews::close)
            }
            val line = hunk?.let { if (it.modifiedCount == 0) it.originalStart else it.modifiedStart }
            Text(
                listOfNotNull(state.scm.head?.branch, line?.let { "Line ${it + 1}" }, side).joinToString(" · "),
                fontFamily = JetBrainsMonoFontFamily, fontSize = 12.sp,
                color = readableOn(c.descriptionForeground, c.quickInputBackground),
            )
            Text(file, fontSize = 12.sp, color = readableOn(c.descriptionForeground, c.quickInputBackground))
            when {
                review.loading -> Text("Reading changes…")
                review.error != null -> {
                    Text(review.error, color = readableOn(c.errorForeground, c.quickInputBackground))
                    Button(onClick = { reviews.reload(review) }) {
                        Icon(Icons.Default.Refresh, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Refresh preview")
                    }
                }
                diff == null || diff.binary -> Text("Binary file. Stage the whole file in Source Control.")
                !diff.originalExists || !diff.modifiedExists -> Text("The file was added or deleted. Review it in Source Control.")
                hunk == null -> Text("No line changes on this side of the index.")
                else -> {
                    key(review.index, hunk) {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 276.dp).clip(RoundedCornerShape(12.dp))) {
                            items(hunk.removed) { DiffLine(it, added = false) }
                            items(hunk.added) { DiffLine(it, added = true) }
                        }
                    }
                    if (reviews.dirty(review)) {
                        Text(
                            "There are unsaved edits. Save the file and review the changes again.",
                            color = readableOn(c.warningForeground, c.quickInputBackground),
                        )
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val stacked = maxWidth / LocalDensity.current.fontScale < 310.dp
                        val navigate: @Composable () -> Unit = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                BarIcon(
                                    Icons.Default.KeyboardArrowUp, "Previous change", c.inputForeground, size = 48.dp,
                                    enabled = review.index > 0 && !review.applying,
                                ) { reviews.move(review, -1) }
                                Text("${review.index + 1} / ${diff.hunks.size}", fontSize = 13.sp)
                                BarIcon(
                                    Icons.Default.KeyboardArrowDown, "Next change", c.inputForeground, size = 48.dp,
                                    enabled = review.index < diff.hunks.lastIndex && !review.applying,
                                ) { reviews.move(review, 1) }
                            }
                        }
                        val apply: @Composable () -> Unit = {
                            Button(
                                onClick = { reviews.apply(review) }, enabled = reviews.canApply(review),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = c.buttonBackground, contentColor = c.buttonForeground),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(when {
                                    review.applying -> "Updating…"
                                    review.staged -> "Unstage change"
                                    else -> "Stage change"
                                })
                            }
                        }
                        if (stacked) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) { navigate(); apply() }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) { navigate(); apply() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffLine(line: ScmDiffLine, added: Boolean) {
    val c = LocalWorkbenchColors.current
    val tone = if (added) {
        if (c.isDark) Color(0xFF75D99B) else Color(0xFF13753E)
    } else c.errorSquiggle
    val background = tone.copy(alpha = 0.09f).compositeOver(c.quickInputBackground)
    val foreground = readableOn(tone, background)
    val highlight = tone.copy(alpha = 0.22f).compositeOver(background)
    val text = buildAnnotatedString {
        append(line.text)
        line.words.forEach { range ->
            if (range.start >= 0 && range.end <= line.text.length && range.end > range.start) {
                addStyle(SpanStyle(background = highlight, color = readableOn(tone, highlight)), range.start, range.end)
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().background(background).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(if (added) "+" else "−", fontFamily = JetBrainsMonoFontFamily, fontSize = 13.sp, color = foreground)
        Text(text, fontFamily = JetBrainsMonoFontFamily, fontSize = 13.sp, lineHeight = 19.sp, color = foreground)
    }
}
