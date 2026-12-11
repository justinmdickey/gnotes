package com.erisdor.gnotes.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * What the device knows about reaching the server, in one place: whether it has a network at all (the system's callback, see
 * `NetworkWatcher`), whether the last call to the server got through, and how many notes hold typing the server has not taken yet.
 * Nothing here polls: every input is pushed by something that was happening anyway.
 */
class SyncMonitor {
    data class State(val networkUp: Boolean = true, val serverUp: Boolean = true, val waiting: Int = 0)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val waitingKeys = HashSet<Any>()

    /** The system's answer to "is there a network". Coming back up forgets an old failure: the next call decides again. */
    fun network(up: Boolean) = _state.update { it.copy(networkUp = up, serverUp = if (up) true else it.serverUp) }

    /** A call to the server got an answer (true) or the connection itself failed (false). */
    fun server(up: Boolean) = _state.update { if (it.serverUp == up) it else it.copy(serverUp = up) }

    /** A note's save has failed and its typing is still only here (true), or it was taken or given up on (false). [key] is one per editor. */
    fun waiting(key: Any, waiting: Boolean) = synchronized(waitingKeys) {
        if (if (waiting) waitingKeys.add(key) else waitingKeys.remove(key)) _state.update { it.copy(waiting = waitingKeys.size) }
    }

    /** True when [e] means the server could not be reached, as opposed to it answering "no". */
    fun unreachable(e: GnotesException) = isUnreachable(e)

    companion object {
        fun isUnreachable(e: GnotesException) = !e.unauthorized && (e.status == 0 && e.cause is java.io.IOException || e.status in 502..504)
    }
}

/** The one line under the header while the device is offline or the server is out of reach; null when everything is fine. */
object SyncLine {
    fun text(s: SyncMonitor.State): String? {
        val n = s.waiting
        val queued = if (n == 1) "1 change waiting" else "$n changes waiting"
        return when {
            !s.networkUp -> if (n > 0) "Offline · $queued" else "Offline · changes sync when you reconnect"
            !s.serverUp -> if (n > 0) "Can't reach the server · $queued" else "Can't reach the server"
            else -> null
        }
    }
}
