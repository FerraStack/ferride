package dev.ferride.workbench

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ferrastack.local.LocalChat as Wire

internal data class LocalModel(val id: String, val name: String)

internal interface ModelConnection {
    fun post(operation: Int, data: Bundle)
    fun stop()
}

/** One in-memory conversation per open workspace. No prompts in the Android saved-state bundle. */
internal class LocalAssistant {
    var visible by mutableStateOf(false)
    var connection: ModelConnection? = null
    var models by mutableStateOf(emptyList<LocalModel>())
        private set
    var model by mutableStateOf<LocalModel?>(null)
        private set
    var turns by mutableStateOf(emptyList<String>())
        private set
    var draft by mutableStateOf("")
    var source by mutableStateOf<ChatTarget?>(null)
    var editing by mutableStateOf(false)
    var pending by mutableStateOf<String?>(null)
        private set
    var partial by mutableStateOf("")
        private set
    var proposal by mutableStateOf<ChatEdit?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
    var online by mutableStateOf(false)
        private set
    var operation by mutableStateOf(0)
        private set
    var resumable by mutableStateOf(false)
        private set
    private var sentTarget: ChatTarget? = null
    private var sentModel: String? = null
    private var link by mutableStateOf<String?>(null)
    private var saved by mutableStateOf(0)
    val linked get() = link != null
    val needsSave get() = linked && saved != turns.size
    val busy get() = operation != 0

    fun open(state: WorkbenchState, explain: Boolean = false) {
        source = state.captureCode()
        if (explain && draft.isEmpty()) draft = "Explain this code and point out potential mistakes."
        editing = false
        visible = true
        notice = if (source == null && state.activeTab?.kind == TabKind.File) {
            "Selection too large. Choose up to 12,000 characters or ask without code."
        } else null
    }

    fun applied() {
        proposal = null
        visible = false
    }

    fun clear() {
        if (busy) return
        turns = emptyList()
        draft = ""
        link = null
        saved = 0
        proposal = null
        notice = null
        sentModel = null
        source = null
        editing = false
    }

    fun disconnected(error: String? = null) {
        if (operation == Wire.ASK) connection?.stop()
        operation = 0
        online = false
        models = emptyList()
        model = null
        pending = null
        sentTarget = null
        partial = ""
        notice = error
    }

    private fun request(op: Int, fill: Bundle.() -> Unit = {}) {
        if (busy) return
        val channel = connection ?: return disconnected("Connect to Lomio first.")
        operation = op
        notice = null
        channel.post(op, Bundle().apply(fill))
    }

    fun refresh() = request(Wire.STATUS)

    fun choose(id: String) = request(Wire.LOAD) { putString("model", id) }

    fun send(state: WorkbenchState) {
        val chosen = model ?: return
        if (busy || draft.isBlank()) return
        val target = source
        if (target != null && !target.current(state)) {
            notice = "The editor changed. Attach the selection again."
            return
        }
        if (editing && target == null) {
            notice = "Select code or a cursor position before requesting an edit."
            return
        }
        val prompt = when {
            target == null -> draft.trim()
            editing && target.original.isEmpty() -> "${draft.trim()}\n\nInsert ${target.language} code at the cursor."
            else -> target.prompt(draft.trim())
        }
        val input = turns + prompt
        if (!Wire.valid(input, completed = false) || input.sumOf { it.length } > Wire.MAX_TEXT - Wire.MAX_REPLY) {
            notice = "Start a new chat or shorten the message. The current conversation is full."
            return
        }
        pending = prompt
        partial = ""
        proposal = null
        sentModel = chosen.id
        sentTarget = target.takeIf { editing }
        request(Wire.ASK) {
            putString("model", chosen.id)
            putBoolean("edit", editing)
            putStringArrayList("turns", ArrayList(input))
        }
    }

    fun stop() {
        if (operation != Wire.ASK) return
        connection?.stop()
        operation = 0
        pending = null
        sentTarget = null
        partial = ""
        notice = "Stopped. Your question is still in the composer."
    }

    fun stopSaving() {
        if (busy) return
        link = null
        saved = 0
        notice = "Future messages stay in Ferride. Previously saved messages stay in Lomio."
    }

    fun save(asCopy: Boolean = false) {
        if (!online || !Wire.valid(turns, completed = true)) return
        // Keep the old association until the user-requested copy has been acknowledged.
        request(Wire.SAVE) {
            putStringArrayList("turns", ArrayList(turns))
            putString("link", link.takeUnless { asCopy })
            putString("model", sentModel)
            putInt("expected", if (asCopy) 0 else saved)
        }
    }

    fun resume() {
        if (turns.isNotEmpty() && !linked) return
        request(Wire.RESUME) { putString("link", link) }
    }

    fun accept(kind: Int, data: Bundle) {
        if (!busy) return
        if (kind == Wire.PARTIAL && operation == Wire.ASK) {
            partial = data.getString("text").orEmpty()
            return
        }
        val op = operation
        operation = 0
        when {
            kind == Wire.MODELS && (op == Wire.STATUS || op == Wire.LOAD) -> {
                val names = data.getStringArrayList("names").orEmpty()
                models = data.getStringArrayList("ids").orEmpty().zip(names) { id, name -> LocalModel(id, name) }
                model = models.find { it.id == data.getString("model") }
                resumable = data.getBoolean("shared")
                online = true
                // Only an explicitly linked, fully saved chat can refresh on return.
                if (op == Wire.STATUS && linked) {
                    when {
                        !resumable -> failure("missing")
                        !needsSave -> resume()
                    }
                }
            }
            kind == Wire.RESULT && op == Wire.ASK -> {
                val answer = data.getString("text").orEmpty()
                val prompt = pending
                if (prompt == null || answer.isBlank()) return failure("empty")
                turns = turns + listOf(prompt, answer)
                pending = null
                draft = ""
                partial = ""
                val target = sentTarget
                sentTarget = null
                val limited = data.getBoolean("limited")
                if (target != null && !limited) {
                    proposal = codeProposal(answer, target.original)?.let(target::prepare)
                }
                source = null
                editing = false
                if (linked) save()
                notice = when {
                    limited && target != null -> "The model reached its limit. Partial code cannot be applied."
                    limited -> "The reply reached the model’s length limit."
                    target != null && proposal == null -> "No single complete replacement to review. The file is unchanged."
                    else -> null
                }
            }
            kind == Wire.SAVED && op == Wire.SAVE -> {
                link = data.getString("link")?.takeIf { it.isNotBlank() } ?: return failure("missing")
                saved = turns.size
                resumable = true
            }
            kind == Wire.HISTORY && op == Wire.RESUME -> {
                val history = data.getStringArrayList("turns")?.toList().orEmpty()
                if (!Wire.valid(history, completed = true)) return failure("history")
                // Import only an extension of what we already have. Never erase a local branch.
                if (history.take(turns.size) != turns) return failure("conflict")
                val id = data.getString("link")?.takeIf { it.isNotBlank() } ?: return failure("missing")
                if (linked && link != id) return failure("missing")
                if (history != turns) proposal = null
                link = id
                turns = history
                saved = history.size
            }
            else -> failure(data.getString("reason"))
        }
    }

    private fun failure(reason: String?) {
        pending = null
        partial = ""
        sentTarget = null
        if (reason in listOf("disabled", "missing")) {
            link = null
            saved = 0
            resumable = false
        }
        if (reason in listOf("disabled", "version")) {
            online = false
            models = emptyList()
            model = null
            resumable = false
        }
        notice = when (reason) {
            "disabled" -> "Allow Ferride to use local models in Lomio → Settings → Ferride. Then reconnect."
            "version" -> "Update Ferride and Lomio to compatible versions."
            "load" -> "The model could not be loaded. Check it in Lomio."
            "model", "changed" -> "The active model changed. Refresh the list and choose a model."
            "confirm" -> "Open Lomio to review the memory warning, then refresh."
            "busy" -> "Lomio is busy. Wait for the current reply to finish."
            "conflict" -> "This chat changed in Lomio. To keep both versions, use Chat options → Save as a copy."
            "missing" -> "That chat was deleted or unlinked. The editor copy is still here."
            "text_only" -> "Only complete text conversations can be resumed here. Continue this chat in Lomio."
            "history" -> "This chat is too long or incomplete. Start a new chat."
            "cancelled" -> "Generation stopped."
            "empty" -> "No answer received. Try a shorter question."
            else -> "Lomio did not finish the request. Reconnect and try again."
        }
    }
}
