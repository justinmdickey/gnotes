package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.AskAction
import com.erisdor.gnotes.model.AskDone
import com.erisdor.gnotes.model.AskMessage
import com.erisdor.gnotes.model.AskSources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One side of a Scribe conversation. [sources] and [actions] belong to an assistant turn. */
data class AskTurn(
    val role: String,
    val text: String,
    val sources: AskSources? = null,
    val cited: List<Int> = emptyList(),
    val actions: List<AskAction> = emptyList(),
    val error: String? = null,
    /** The server has said its last word on this turn. A finished turn with no text means Scribe found nothing to say. */
    val finished: Boolean = false,
)

typealias AskCall = suspend (messages: List<AskMessage>, onSources: (AskSources) -> Unit, onText: (String) -> Unit, onAction: (AskAction) -> Unit) -> AskDone

/** A Scribe/Ask conversation: sends the whole history with each question, streams the reply into the last turn, and can undo what Scribe changed. */
class AskChat(private val scope: CoroutineScope, private val ask: AskCall, private val undo: suspend (AskAction) -> Unit) {
    private val _turns = MutableStateFlow<List<AskTurn>>(emptyList())
    val turns: StateFlow<List<AskTurn>> = _turns
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private fun editLast(f: (AskTurn) -> AskTurn) = _turns.update { it.dropLast(1) + f(it.last()) }

    fun send(question: String) {
        val q = question.trim()
        if (q.isEmpty() || _busy.value) return
        // A question whose answer failed is left out, with the failed answer.
        val past = _turns.value
        val history = past.filterIndexed { i, t -> t.error == null && t.text.isNotBlank() && past.getOrNull(i + 1)?.error == null }
            .map { AskMessage(it.role, it.text) } + AskMessage("user", q)
        _turns.update { it + AskTurn("user", q) + AskTurn("assistant", "") }
        _busy.value = true
        scope.launch {
            try {
                val done = ask(
                    history,
                    { s -> editLast { it.copy(sources = s) } },
                    { piece -> editLast { it.copy(text = it.text + piece) } },
                    { a -> editLast { it.copy(actions = it.actions + a) } },
                )
                editLast { it.copy(text = done.answer ?: it.text, cited = done.cited, finished = true) }
            } catch (e: GnotesException) {
                editLast { it.copy(error = e.message ?: "Scribe couldn't answer.") }
            } finally {
                _busy.value = false
            }
        }
    }

    /** Reverses one change Scribe made; the action leaves the list when the server accepts. Returns an error message, or null. */
    suspend fun undoAction(turn: Int, action: AskAction): String? = try {
        undo(action)
        _turns.update { ts -> ts.mapIndexed { i, t -> if (i == turn) t.copy(actions = t.actions - action) else t } }
        null
    } catch (e: GnotesException) { e.message ?: "Couldn't undo that." }

    fun clear() { if (!_busy.value) _turns.value = emptyList() }
}
