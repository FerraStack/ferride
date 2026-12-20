package dev.ferride.workbench

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferrastack.local.LocalChat as Wire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalAssistantTest {
    private val requests = mutableListOf<Pair<Int, Bundle>>()
    private val assistant = LocalAssistant().apply {
        connection = object : ModelConnection {
            override fun post(operation: Int, data: Bundle) {
                requests += operation to data
            }

            override fun stop() {}
        }
    }

    private fun status(shared: Boolean = true) {
        assistant.refresh()
        assertEquals(Wire.STATUS, requests.last().first)
        assistant.accept(Wire.MODELS, Bundle().apply {
            putBoolean("shared", shared)
            putStringArrayList("ids", arrayListOf("model-A"))
            putStringArrayList("names", arrayListOf("Coder"))
            putString("model", "model-A")
        })
    }

    private fun history(vararg words: String) {
        assertEquals(Wire.RESUME, requests.last().first)
        assistant.accept(Wire.HISTORY, Bundle().apply {
            putString("link", "L")
            putStringArrayList("turns", ArrayList(words.toList()))
        })
    }

    private fun linked() {
        status()
        assertEquals("No history fetch before an explicit choice", listOf(Wire.STATUS), requests.map { it.first })
        assistant.resume()
        history("first", "answer")
        assertTrue(assistant.linked)
    }

    @Test
    fun checksOnlyTheLinkedChatOnReturnAndPreservesDraft() {
        linked()
        assistant.draft = "unfinished"
        assistant.disconnected()
        status()
        assertEquals("L", requests.last().second.getString("link"))
        history("first", "answer", "second", "follow-up")
        assertEquals("follow-up", assistant.turns.last())
        assertEquals("unfinished", assistant.draft)
        assertFalse(assistant.needsSave)
        assistant.stopSaving()
        status()
        assertFalse(assistant.linked)
        assertEquals(4, assistant.turns.size)
        assertEquals(Wire.STATUS, requests.last().first)
    }

    @Test
    fun conflictsNeverReplaceLocalTurnsAndOnlyACopyUsesANewAssociation() {
        linked()
        val state = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        assistant.draft = "editor"
        assistant.send(state)
        assistant.accept(Wire.RESULT, Bundle().apply { putString("text", "generated") })
        val (op, saved) = requests.last()
        assertEquals(Wire.SAVE, op)
        assertEquals("L", saved.getString("link"))
        assertEquals(2, saved.getInt("expected"))
        assistant.accept(Wire.FAILURE, Bundle().apply { putString("reason", "conflict") })
        assertTrue(assistant.needsSave)
        status()
        assertEquals("Do not request history over pending changes", Wire.STATUS, requests.last().first)
        assistant.resume()
        history("first", "answer", "mobile", "different")
        assertEquals(listOf("first", "answer", "editor", "generated"), assistant.turns)
        assertTrue(assistant.notice!!.contains("Save as a copy"))
        assistant.save(asCopy = true)
        val copy = requests.last().second
        assertNull(copy.getString("link"))
        assertEquals(0, copy.getInt("expected"))
        assertEquals(assistant.turns, copy.getStringArrayList("turns"))
        assistant.accept(Wire.SAVED, Bundle().apply { putString("link", "new") })
        status()
        assertEquals("new", requests.last().second.getString("link"))
    }

    @Test
    fun revokedAccessAndMissingHistoryForgetTheLinkWithoutDeletingTheEditorCopy() {
        linked()
        status(shared = false)
        assertFalse(assistant.linked)
        assertEquals(listOf("first", "answer"), assistant.turns)
        assistant.clear()
        status()
        assistant.resume()
        history("first", "answer")
        assistant.refresh()
        assistant.accept(Wire.FAILURE, Bundle().apply { putString("reason", "disabled") })
        assertFalse(assistant.linked)
        assertFalse(assistant.resumable)
        assertFalse(assistant.online)
        assertEquals(listOf("first", "answer"), assistant.turns)
        status()
        assertEquals(Wire.STATUS, requests.last().first)
    }
}
