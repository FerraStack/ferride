package dev.ferride.scm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ferride.core.ScmChange
import dev.ferride.core.ScmFileDiff
import dev.ferride.core.ScmGroup
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// An addition, deletion or conflict is a file-level change. Applying its lines alone
// could leave an empty file in the index or overwrite a merge entry.
internal val ScmChange.canReviewLines: Boolean
    get() = letter == "M" && !deleted && group != ScmGroup.MERGE

internal data class ChangeReview(
    val repo: ScmRepo,
    val change: ScmChange,
    val diff: ScmFileDiff? = null,
    val index: Int = 0,
    val loading: Boolean = true,
    val applying: Boolean = false,
    val error: String? = null,
) {
    val staged get() = change.group == ScmGroup.INDEX
    val hunk get() = diff?.hunks?.getOrNull(index)
    val file get() = "${repo.root.trimEnd('/')}/${change.path}"
}

/** A review belongs to one repository and one side of its index, independent of the active editor group. */
internal class ChangeReviews(
    private val wb: WorkbenchState,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    var current by mutableStateOf<ChangeReview?>(null)
        private set

    fun close() { current = null }

    fun forActiveFile(): ScmChange? {
        val repo = wb.scm.repo ?: return null
        val path = wb.activeTab?.path ?: return null
        val relative = path.removePrefix("${repo.root.trimEnd('/')}/")
        val changes = wb.scm.changes.filter { it.path == relative && it.canReviewLines }
        return changes.firstOrNull { it.group == ScmGroup.WORKING_TREE } ?: changes.firstOrNull()
    }

    fun dirty(review: ChangeReview): Boolean =
        wb.allTabs.any { it.kind == TabKind.File && it.path == review.file && it.dirty }

    fun open(change: ScmChange) {
        if (!change.canReviewLines) return wb.scm.open(change)
        val repo = wb.scm.repo ?: return
        if (!wb.sideBarDocked) wb.sideBarVisible = false
        load(ChangeReview(repo, change))
    }

    fun reload(review: ChangeReview) {
        if (current === review && !review.applying) load(review.copy(loading = true, diff = null, error = null))
    }

    private fun load(request: ChangeReview) {
        if (wb.scm.repo !== request.repo) return
        current = request
        scope.launch {
            val result = withContext(io) { runCatching { request.repo.diff(request.change.path, request.staged) } }
            if (current !== request || wb.scm.repo !== request.repo) return@launch
            current = result.fold(
                onSuccess = { diff ->
                    request.copy(
                        diff = diff, loading = false,
                        index = request.index.coerceIn(0, diff.hunks.lastIndex.coerceAtLeast(0)),
                    )
                },
                onFailure = { request.copy(loading = false, error = it.message ?: "Could not load changes.") },
            )
        }
    }

    fun move(review: ChangeReview, offset: Int) {
        if (current !== review || review.applying || review.loading) return
        val index = review.index + offset
        if (review.diff?.hunks?.getOrNull(index) != null) current = review.copy(index = index)
    }

    fun canApply(review: ChangeReview): Boolean {
        val diff = review.diff ?: return false
        return current === review && wb.scm.repo === review.repo && review.change.canReviewLines &&
            !review.loading && !review.applying && review.error == null && !dirty(review) &&
            diff.originalExists && diff.modifiedExists && !diff.binary && diff.path == review.change.path &&
            review.hunk != null && wb.scm.operation == null
    }

    fun apply(review: ChangeReview) {
        if (!canApply(review)) return
        val hunk = review.hunk ?: return
        val diff = review.diff ?: return
        val repo = review.repo
        val busy = review.copy(applying = true)
        current = busy
        scope.launch {
            // The native hunk id is positional. Edits with the same dimensions must
            // also invalidate the preview, so compare both texts before staging.
            val result = withContext(io) {
                runCatching {
                    val fresh = repo.diff(diff.path, review.staged)
                    check(fresh == diff && repo.status().any { it.path == diff.path && it.group == review.change.group && it.canReviewLines }) {
                        "This file changed. Refresh the preview before continuing."
                    }
                    if (review.staged) repo.unstageHunks(diff.path, listOf(hunk))
                    else repo.stageHunks(diff.path, listOf(hunk))
                }
            }
            if (wb.scm.repo !== repo) return@launch
            wb.scm.refresh()
            if (current !== busy) return@launch
            result.fold(
                onFailure = { current = review.copy(error = it.message ?: "Could not update the index.") },
                onSuccess = {
                    if (diff.hunks.size > 1) {
                        load(review.copy(diff = null, loading = true))
                    } else {
                        current = null
                        val action = if (review.staged) "Unstaged" else "Staged"
                        wb.message = "$action change in ${review.change.path}"
                    }
                },
            )
        }
    }
}
