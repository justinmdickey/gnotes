package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Locale

class PropsLogicTest {
    private fun fixture(name: String): String =
        (File("docs/fixtures/$name").takeIf { it.isFile } ?: File("../docs/fixtures/$name")).readText()
    private val note = GnotesApi.DefaultJson.decodeFromString(Note.serializer(), fixture("note-typed.json"))
    private val types = GnotesApi.DefaultJson.decodeFromString(TypesReply.serializer(), fixture("types.json")).types
    private val book = types.first { it.name == "Book" }
    private fun prop(name: String) = note.properties.first { it.name == name }
    private fun empty(kind: String, name: String = "P", id: String = "p1") = PropertyValue(id, name, kind)

    @Test fun aTypedNoteDecodesWithItsPropertiesInOrder() {
        assertEquals("Book", note.type?.name); assertEquals("book", note.type?.icon)
        assertEquals(listOf("Author", "Status", "Rating", "Started", "Part of", "Pages"), note.properties.map { it.name })
        assertEquals(setOf("text", "choice", "rating", "date", "link", "number"), note.properties.map { it.kind }.toSet())
    }

    @Test fun valuesReadByKind() {
        assertEquals("Frank Herbert", PropsLogic.text(prop("Author")))
        assertEquals(5, PropsLogic.rating(prop("Rating")))
        assertEquals(688.0, PropsLogic.number(prop("Pages"))!!, 0.0)
        assertEquals(listOf("Dune Saga"), PropsLogic.links(prop("Part of")).map { it.title })
        assertEquals("Done", PropsLogic.text(prop("Status")))
        assertNotNull(prop("Status").optionId)
    }

    @Test fun anEmptyOneIsNotSet() {
        assertFalse(PropsLogic.isSet(empty("text"))); assertFalse(PropsLogic.isSet(empty("rating").copy(value = JsonNull)))
        assertFalse(PropsLogic.isSet(empty("text").copy(value = JsonPrimitive(""))))
        assertFalse(PropsLogic.isSet(empty("link").copy(value = JsonArray(emptyList()))))
        assertTrue(PropsLogic.isSet(prop("Author")))
    }

    @Test fun numbersCarryTheirUnitAndAcceptACommaDecimal() {
        val min = PropDef("t", "Time", "number", unit = "min")
        val money = PropDef("m", "Cost", "number", unit = "$", unitBefore = true)
        assertEquals("35 min", PropsLogic.formatNumber(35.0, min, Locale.US))
        assertEquals("$12.5", PropsLogic.formatNumber(12.5, money, Locale.US))
        assertEquals("1,200", PropsLogic.formatNumber(1200.0, null, Locale.US))
        assertEquals(2.5, PropsLogic.parseNumber("2,5")!!, 0.0)
        assertNull(PropsLogic.parseNumber("abc")); assertNull(PropsLogic.parseNumber("NaN"))
    }

    @Test fun datesReadLikeTheWeb() {
        assertEquals("Nov 10, 2026", PropsLogic.formatDate("2026-11-10", Locale.US))
        assertEquals("not a date", PropsLogic.formatDate("not a date", Locale.US))
    }

    @Test fun theSummaryIsTheFirstThreeValuesThatAreSet() {
        val vals = listOf(empty("text", "Skipped", "a"), prop("Author"), prop("Status"), prop("Rating"), prop("Started"))
        val chips = PropsLogic.summary(vals, book.properties, locale = Locale.US).map { it.text }
        assertEquals(listOf("Frank Herbert", "Done", "★★★★★"), chips)
        assertTrue(PropsLogic.summary(listOf(empty("text")), emptyList()).isEmpty())
    }

    @Test fun aLinkInTheSummaryShowsItsTitle() {
        assertEquals(listOf("Dune Saga"), PropsLogic.summary(listOf(prop("Part of")), book.properties).map { it.text })
    }

    @Test fun textIsTrimmedCappedAndClearedWhenBlank() {
        val v = empty("text")
        assertEquals(JsonPrimitive("hi"), PropsLogic.setText(v, "  hi ")!!.send)
        assertEquals(PropsLogic.TEXT_MAX, (PropsLogic.setText(v, "x".repeat(900))!!.send as JsonPrimitive).content.length)
        assertNull("no change, nothing sent", PropsLogic.setText(prop("Author"), "Frank Herbert"))
        assertEquals(JsonNull, PropsLogic.setText(prop("Author"), "   ")!!.send)
        assertNull(PropsLogic.setText(v, "  "))
    }

    @Test fun ratingTapSetsAndTheSameStarClears() {
        val v = empty("rating")
        assertEquals(JsonPrimitive(3), PropsLogic.setRating(v, 3)!!.send)
        assertEquals(3, PropsLogic.rating(PropsLogic.setRating(v, 3)!!.shown))
        assertEquals(JsonNull, PropsLogic.setRating(prop("Rating"), 5)!!.send)
        assertNull(PropsLogic.setRating(v, 0))
    }

    @Test fun aRatingAnotherClientWroteAsADoubleStillReadsAsStars() {
        // The Linux app used to write 4.0; the server sends it back as 4.0, which intOrNull read as no rating at all.
        val v = empty("rating").copy(value = JsonPrimitive(4.0))
        assertEquals(4, PropsLogic.rating(v))
        assertEquals("\u2605\u2605\u2605\u2605", PropsLogic.display(v, null))
        assertEquals(5, PropsLogic.rating(empty("rating").copy(value = JsonPrimitive(4.6))))
        assertEquals("tapping the star that is already lit clears it, whichever way it was written", JsonNull, PropsLogic.setRating(v, 4)!!.send)
        assertEquals(JsonPrimitive(5), PropsLogic.setRating(v, 5)!!.send)
    }

    @Test fun aDateRangeReadsShowsAndSetsEitherEnd() {
        val today = java.time.LocalDate.of(2026, 12, 13)
        val v = empty("daterange")
        assertTrue(PropsLogic.range(v).isEmpty); assertNull(PropsLogic.display(v, null))
        val obj = { s: String?, e: String? -> v.copy(value = JsonObject(mapOf("start" to (s?.let(::JsonPrimitive) ?: JsonNull), "end" to (e?.let(::JsonPrimitive) ?: JsonNull)))) }
        assertEquals("Dec 3 \u2192 Dec 12", PropsLogic.formatRange(PropsLogic.range(obj("2026-12-03", "2026-12-12")), today, Locale.US))
        assertEquals("Started Dec 3", PropsLogic.formatRange(PropsLogic.range(obj("2026-12-03", null)), today, Locale.US))
        assertEquals("Finished Dec 12", PropsLogic.formatRange(PropsLogic.range(obj(null, "2026-12-12")), today, Locale.US))
        assertEquals("Nov 28, 2025 \u2192 Jan 2", PropsLogic.formatRange(PropsLogic.range(obj("2025-11-28", "2026-01-02")), today, Locale.US))
        // The stored two-item list reads the same as the API's object.
        assertEquals(PropsLogic.range(obj("2026-12-03", null)), PropsLogic.range(v.copy(value = JsonArray(listOf(JsonPrimitive("2026-12-03"), JsonPrimitive(""))))))
        // Setting: both ends, only the start, and clearing; the same range again sends nothing.
        val both = PropsLogic.setDateRange(v, "2026-12-03", "2026-12-12")!!
        assertEquals(JsonObject(mapOf("start" to JsonPrimitive("2026-12-03"), "end" to JsonPrimitive("2026-12-12"))), both.send)
        assertNull(PropsLogic.setDateRange(both.shown, "2026-12-03", "2026-12-12"))
        val startOnly = PropsLogic.setDateRange(both.shown, "2026-12-03", null)!!
        assertEquals(JsonObject(mapOf("start" to JsonPrimitive("2026-12-03"), "end" to JsonNull)), startOnly.send)
        assertEquals(JsonNull, PropsLogic.setDateRange(startOnly.shown, null, null)!!.send)
        assertNull(PropsLogic.setDateRange(v, null, null))
    }

    @Test fun aChoiceIsSentByOptionIdAndShownByLabel() {
        val status = book.properties.first { it.name == "Status" }
        val reading = status.options.first { it.label == "Reading" }
        val c = PropsLogic.setChoice(prop("Status"), status, reading.id)!!
        assertEquals(JsonPrimitive(reading.id), c.send); assertEquals("Reading", PropsLogic.text(c.shown)); assertEquals(reading.id, c.shown.optionId)
        assertEquals(JsonNull, PropsLogic.setChoice(prop("Status"), status, null)!!.send)
        assertNull("same option", PropsLogic.setChoice(prop("Status"), status, prop("Status").optionId))
        assertNull("an option the type doesn't have", PropsLogic.setChoice(prop("Status"), status, "nope"))
    }

    @Test fun numberAndDateChanges() {
        assertEquals(JsonPrimitive(12.5), PropsLogic.setNumber(empty("number"), 12.5)!!.send)
        assertEquals(JsonNull, PropsLogic.setNumber(prop("Pages"), null)!!.send)
        assertNull(PropsLogic.setNumber(prop("Pages"), 688.0))
        assertEquals(JsonPrimitive("2026-12-25"), PropsLogic.setDate(prop("Started"), "2026-12-25")!!.send)
        assertEquals(JsonNull, PropsLogic.setDate(prop("Started"), null)!!.send)
    }

    @Test fun singleLinkReplacesAndMultiLinkAddsWithoutDuplicates() {
        val single = book.properties.first { it.name == "Part of" }
        val a = LinkRef("a", "A"); val b = LinkRef("b", "B")
        assertEquals(JsonPrimitive("b"), PropsLogic.setLinks(prop("Part of"), single, listOf(b))!!.send)
        assertEquals(JsonNull, PropsLogic.setLinks(prop("Part of"), single, emptyList())!!.send)
        val multi = PropDef("m", "Related", "link", multi = true); val v = empty("link", "Related", "m").copy(multi = true)
        assertEquals(JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))), PropsLogic.setLinks(v, multi, listOf(a, b, a))!!.send)
        assertEquals(listOf("a"), PropsLogic.links(PropsLogic.setLinks(v, multi, listOf(a))!!.shown).map { it.id })
    }

    @Test fun theGridListsTheTypesPropertiesInOrderEvenWhenTheNoteHasNoValue() {
        val partial = note.properties.filter { it.name == "Rating" }
        val grid = PropsLogic.align(book, partial)
        assertEquals(book.properties.map { it.name }, grid.map { it.name })
        assertEquals(5, PropsLogic.rating(grid.first { it.name == "Rating" })); assertFalse(PropsLogic.isSet(grid.first { it.name == "Author" }))
        assertEquals(partial, PropsLogic.align(null, partial))
    }

    @Test fun thePickerShowsYourLiveTypesAndTheNoteCurrentOne() {
        val mine = NoteType("1", "Zed", mine = true, position = 1); val first = NoteType("2", "Alpha", mine = true, position = 0)
        val others = NoteType("3", "Theirs", mine = false); val gone = NoteType("4", "Gone", mine = true, deleted = true)
        assertEquals(listOf("Alpha", "Zed"), PropsLogic.pickable(listOf(mine, others, first, gone), null).map { it.name })
        assertEquals(listOf("Alpha", "Zed", "Theirs").sorted(), PropsLogic.pickable(listOf(mine, others, first, gone), "3").map { it.name }.sorted())
        assertEquals("Author · Status · Rating · Started · Part of · Pages", PropsLogic.propSummary(book))
    }

    @Test fun linkCandidatesSkipTheNoteItselfAndTheLinkedOnes() {
        val notes = listOf("a" to "Alpha", "b" to "Beta", "c" to "Gamma", "self" to "Me")
        assertEquals(listOf("b", "c"), PropsLogic.linkCandidates(notes, "self", setOf("a"), "").map { it.first })
        assertEquals(listOf("c"), PropsLogic.linkCandidates(notes, "self", emptySet(), "gam").map { it.first })
    }

    @Test fun relationsAndTreeFieldsDecode() {
        val rel = GnotesApi.DefaultJson.decodeFromString(RelationsReply.serializer(), fixture("relations.json")).groups
        assertEquals("Book", rel.single().typeName); assertEquals("Part of", rel.single().propName); assertEquals("Dune", rel.single().notes.single().title)
        val tree = GnotesApi.DefaultJson.decodeFromString(Tree.serializer(), fixture("tree-typed.json"))
        assertNotNull(tree.notebooks.first { it.name == "Library" }.defaultTypeId)
        assertEquals(setOf("Dune", "Piranesi", "Dune Saga", ""), tree.notes.filter { it.typeId != null && it.notebookId != null && it.title != "Shakshuka" }.map { it.title }.toSet())
    }

    @Test fun listPreviewsLoseTheirMarkdownMarks() {
        assertEquals("Buy milk", TreeRepository.stripMarks("- [ ] Buy milk"))
        assertEquals("Chapter one", TreeRepository.stripMarks("## Chapter one"))
        assertEquals("bold and code and a link", TreeRepository.stripMarks("**bold** and `code` and [a link](https://x.y)"))
        assertEquals("see Dune", TreeRepository.stripMarks("see [[Dune]]"))
        assertEquals("first", TreeRepository.previewOf("Title\n\n1. first"))
    }

    @Test fun aWrittenDateInAPreviewReadsAsItsLabel() {
        val today = java.time.LocalDate.of(2026, 12, 10)
        assertEquals("Call Sam Today", TreeRepository.stripMarks("Call Sam @2026-12-10", today))
    }

    @Test fun clearDoneTakesTickedItemsButNotTheTitleOrFencedOnes() {
        val t = "# Plan\n- [x] one\n- [ ] two\n```\n- [x] code\n```\n- [X] three"
        val (out, n) = TasksLogic.clearDone(t)
        assertEquals(2, n); assertEquals("# Plan\n- [ ] two\n```\n- [x] code\n```", out)
        assertTrue(TasksLogic.hasChecklist(t)); assertFalse(TasksLogic.hasChecklist("# Plan\ntext"))
        assertEquals(0, TasksLogic.clearDone("- [x] title line is never touched").second)
    }

    @Test fun anInviteLinkNamesTheServerAndTheToken() {
        assertEquals(LaunchAction.Join("https://notes.example.com", "abcDEF123456"), LaunchActions.join("https://notes.example.com/join/abcDEF123456"))
        assertEquals(LaunchAction.Join("http://10.0.2.2:18517", "abcDEF123456"), LaunchActions.join(" http://10.0.2.2:18517/join/abcDEF123456/?x=1 "))
        assertNull(LaunchActions.join("https://notes.example.com/n/abcDEF123456")); assertNull(LaunchActions.join(null))
        assertEquals(LaunchAction.Join("https://a.b", "abcDEF123456"), LaunchActions.from("android.intent.action.VIEW", null, null, "https://a.b/join/abcDEF123456", emptyList()))
    }

    @Test fun doubleBracketsOpenASuggestionAndCompleteToALink() {
        assertEquals(4 to "Du", MarkdownEdit.wikiQuery("See [[Du", 8)); assertEquals(0 to "", MarkdownEdit.wikiQuery("[[", 2))
        assertNull(MarkdownEdit.wikiQuery("See [[Dune]] and", 15)); assertNull(MarkdownEdit.wikiQuery("plain text", 5)); assertNull(MarkdownEdit.wikiQuery("[[a\nb", 6))
        val e = MarkdownEdit.completeWiki(Edit("See [[Du", 8), 4, "Dune")
        assertEquals("See [[Dune]]", e.text); assertEquals(12, e.start)
        assertEquals("See [[Dune]] x", MarkdownEdit.completeWiki(Edit("See [[Du]] x", 8), 4, "Dune").text)
    }
}
