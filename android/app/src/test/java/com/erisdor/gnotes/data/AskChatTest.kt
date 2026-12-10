package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.AskAction
import com.erisdor.gnotes.model.AskDone
import com.erisdor.gnotes.model.AskMessage
import com.erisdor.gnotes.model.AskSources
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AskChatTest {
    @Test fun streamsAnAnswerAndKeepsSourcesAndActions() = runTest {
        val seen = mutableListOf<List<AskMessage>>()
        val chat = AskChat(TestScope(UnconfinedTestDispatcher(testScheduler)), { msgs, onS, onT, onA ->
            seen += msgs
            onS(AskSources(query = "q")); onT("Rice "); onT("and salt [1]"); onA(AskAction(kind = "append", note = "n1", text = "x"))
            AskDone(answer = null, cited = listOf(1))
        }, {})
        chat.send("what is in the pantry?")
        val t = chat.turns.value
        assertEquals(listOf("user", "assistant"), t.map { it.role })
        assertEquals("Rice and salt [1]", t[1].text); assertEquals(listOf(1), t[1].cited)
        assertEquals("q", t[1].sources?.query); assertEquals(1, t[1].actions.size)
        assertFalse(chat.busy.value); assertTrue(t[1].finished)
    }

    @Test fun noAnswerStillFinishes() = runTest {
        val chat = AskChat(TestScope(UnconfinedTestDispatcher(testScheduler)), { _, onS, _, _ -> onS(AskSources(query = "q")); AskDone() }, {})
        chat.send("x")
        assertTrue(chat.turns.value[1].finished); assertEquals("", chat.turns.value[1].text)
    }

    @Test fun nextQuestionCarriesTheHistory() = runTest {
        val seen = mutableListOf<List<AskMessage>>()
        val chat = AskChat(TestScope(UnconfinedTestDispatcher(testScheduler)), { msgs, _, onT, _ -> seen += msgs; onT("A"); AskDone() }, {})
        chat.send("one"); chat.send("two")
        assertEquals(listOf("user" to "one", "assistant" to "A", "user" to "two"), seen[1].map { it.role to it.text })
    }

    @Test fun failureShowsOnTheTurnAndIsLeftOutOfTheHistory() = runTest {
        var n = 0
        val seen = mutableListOf<List<AskMessage>>()
        val chat = AskChat(TestScope(UnconfinedTestDispatcher(testScheduler)), { msgs, _, onT, _ -> seen += msgs; if (n++ == 0) throw GnotesException("No Ask service") else { onT("ok"); AskDone() } }, {})
        chat.send("one")
        assertEquals("No Ask service", chat.turns.value[1].error)
        chat.send("two")
        assertEquals(listOf("two"), seen[1].map { it.text })
    }

    @Test fun undoRemovesTheAction() = runTest {
        val a = AskAction(kind = "append", note = "n")
        var undone: AskAction? = null
        val chat = AskChat(TestScope(UnconfinedTestDispatcher(testScheduler)), { _, _, _, onA -> onA(a); AskDone(answer = "done") }, { undone = it })
        chat.send("add milk")
        assertNull(chat.undoAction(1, a)); assertEquals(a, undone); assertTrue(chat.turns.value[1].actions.isEmpty())
    }

    @Test fun undoFailureKeepsTheAction() = runTest {
        val a = AskAction(kind = "append", note = "n")
        val chat = AskChat(TestScope(UnconfinedTestDispatcher(testScheduler)), { _, _, _, onA -> onA(a); AskDone() }, { throw GnotesException("Changed since") })
        chat.send("x")
        assertEquals("Changed since", chat.undoAction(1, a)); assertEquals(1, chat.turns.value[1].actions.size)
    }
}
