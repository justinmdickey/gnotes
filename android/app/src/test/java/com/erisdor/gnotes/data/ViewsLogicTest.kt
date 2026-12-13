package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class ViewsLogicTest {
    private val L = Locale.US
    private val today = LocalDate.of(2026, 12, 10)
    private val author = PropDef("a", "Author", "text")
    private val status = PropDef("s", "Status", "choice", options = listOf(PropOption("o1", "Done", "green"), PropOption("o2", "Reading", "blue")))
    private val rating = PropDef("r", "Rating", "rating")
    private val pages = PropDef("p", "Pages", "number")
    private val started = PropDef("d", "Started", "date")
    private val book = NoteType("t1", "Book", "book", mine = true, properties = listOf(author, status, rating, pages, started))
    private val other = NoteType("t2", "Recipe", "recipe", mine = true, properties = listOf(PropDef("x", "Time", "number")))
    private val nbs = listOf(
        Notebook("n1", null, "Library", defaultTypeId = "t1"), Notebook("n2", "n1", "Shelf"), Notebook("n3", null, "Kitchen", defaultTypeId = "t1"),
    )
    private fun q(vararg c: ViewCond, sort: List<ViewSort> = emptyList()) = ViewQuery("t1", c.toList(), sort)
    private fun row(props: Map<String, JsonElement> = emptyMap(), tags: List<String> = emptyList()) =
        ViewRow("r1", "Piranesi", "n2", 1796887562018, false, tags, props)

    @Test fun opWordsMatchTheWeb() {
        assertEquals("is under", ViewsLogic.opWord("lt")); assertEquals("is at least", ViewsLogic.opWord("gte"))
        assertEquals("is not empty", ViewsLogic.opWord("not_empty")); assertEquals("is in", ViewsLogic.opWord("in"))
        assertFalse(ViewsLogic.needsValue("empty")); assertTrue(ViewsLogic.needsValue("eq"))
        assertTrue("gte" in ViewsLogic.opsFor("rating")); assertTrue("contains" in ViewsLogic.opsFor("text"))
    }

    @Test fun sortWordsPerKind() {
        val f = ViewsLogic.fields(book)
        assertEquals("Highest first", ViewsLogic.sortWord(f.first { it.id == "r" }, "desc"))
        assertEquals("A to Z", ViewsLogic.sortWord(f.first { it.id == "a" }, "asc"))
        assertEquals("Newest first", ViewsLogic.sortWord(f.first { it.id == "d" }, "desc"))
        assertEquals("Rating, Highest first", ViewsLogic.sortLabel(q(sort = listOf(ViewSort("r", "desc"))), f))
        assertEquals(ViewsLogic.NEWEST, ViewsLogic.sortLabel(q(), f))
    }

    @Test fun buildMakesWholeNumbersLongsAndRejectsEmpties() {
        val f = ViewsLogic.fields(book).first { it.id == "p" }
        val ok = ViewsLogic.build(f, CondDraft(null, "p", "gt", text = "300"))
        assertEquals(JsonPrimitive(300L), ok.cond!!.value)
        assertNull(ViewsLogic.build(f, CondDraft(null, "p", "gt", text = "")).cond)
        assertNotNull(ViewsLogic.build(f, CondDraft(null, "p", "gt", text = "")).error)
        assertNull(ViewsLogic.build(f, CondDraft(null, "p", "empty")).cond!!.value)
    }

    @Test fun draftRoundTripsAnExistingCondition() {
        val f = ViewsLogic.fields(book).first { it.id == "s" }
        val c = ViewCond("s", "in", JsonArray(listOf(JsonPrimitive("o1"))))
        val d = ViewsLogic.draftFor(f, c, 0)
        assertEquals(listOf("o1"), d.choices)
        assertEquals(c.op, ViewsLogic.build(f, d).cond!!.op)
    }

    @Test fun conditionsCapAtTen() {
        var query = q()
        repeat(10) { query = ViewsLogic.withCond(query, null, ViewCond("a", "contains", JsonPrimitive("x")))!! }
        assertNull(ViewsLogic.withCond(query, null, ViewCond("a", "contains", JsonPrimitive("y"))))
        assertNotNull(ViewsLogic.withCond(query, 3, ViewCond("a", "contains", JsonPrimitive("y"))))
    }

    @Test fun changeTypeDropsWhatTheNewTypeLacks() {
        val moved = ViewsLogic.changeType(q(ViewCond("r", "gte", JsonPrimitive(4)), ViewCond("tag", "eq", JsonPrimitive("x")), sort = listOf(ViewSort("r", "desc"))), other)
        assertEquals("t2", moved.typeId)
        assertEquals(listOf("tag"), moved.conds.map { it.field }); assertTrue(moved.sort.isEmpty())
    }

    @Test fun aDateRangeIsTwoDateFieldsToAView() {
        val read = PropDef("rd", "Read", "daterange")
        val t = NoteType("t1", "Book", "book", mine = true, properties = listOf(author, read))
        val f = ViewsLogic.fields(t)
        assertEquals(listOf("a", "rd", "rd.end"), f.take(3).map { it.id })
        assertEquals(listOf("Read (start)", "Read (end)"), f.filter { it.id.startsWith("rd") }.map { it.name })
        assertTrue(f.filter { it.id.startsWith("rd") }.all { it.kind == "date" })
        assertEquals(listOf("Oldest first", "Newest first"), ViewsLogic.sortable(f).first { it.id == "rd.end" }.let { listOf(ViewsLogic.sortWord(it, "asc"), ViewsLogic.sortWord(it, "desc")) })
        // A condition or sort on the finish survives staying on the same type, and goes with a type that lacks the property.
        val kept = ViewsLogic.changeType(q(ViewCond("rd.end", "before", JsonPrimitive("today")), sort = listOf(ViewSort("rd.end", "asc"))), t)
        assertEquals(listOf("rd.end"), kept.conds.map { it.field }); assertEquals(listOf("rd.end"), kept.sort.map { it.field })
        val gone = ViewsLogic.changeType(q(ViewCond("rd.end", "before", JsonPrimitive("today")), sort = listOf(ViewSort("rd", "asc"))), other)
        assertTrue(gone.conds.isEmpty() && gone.sort.isEmpty())
        // The cell and the card say the range in words.
        val r = row(mapOf("rd" to JsonObject(mapOf("start" to JsonPrimitive("2026-12-03"), "end" to JsonNull))))
        val col = ViewsLogic.allColumns(t).first { it.id == "rd" }
        assertEquals(listOf<ViewCell>(ViewCell.Meta("Started Dec 3")), ViewsLogic.cells(r, col, ViewRun(), nbs, today, L))
    }

    @Test fun columnsToggleAndCapAtTwelve() {
        val layout = ViewsLogic.defaultLayout(book)
        assertEquals(listOf("a", "s", "r", "p", "d", "tags"), ViewsLogic.columnIds(layout))
        val off = ViewsLogic.toggleColumn(layout, book, "p")!!
        assertFalse("p" in ViewsLogic.columnIds(off))
        val full = ViewsLogic.layout((1..12).map { "c$it" }, layout)
        assertNull(ViewsLogic.toggleColumn(full, book, "a"))
    }

    @Test fun layoutKeepsUnknownKeysForTheBoardPhase() {
        val base = buildJsonObject { put("kind", "table"); put("group_by", "s"); put("columns", JsonArray(emptyList())) }
        val out = ViewsLogic.toggleColumn(base, book, "a")!!
        assertEquals(JsonPrimitive("s"), out["group_by"])
    }

    @Test fun countLineSaysOfWhenFiltered() {
        assertEquals("8 books", ViewsLogic.countLine(ViewRun(8, 8), "Book"))
        assertEquals("3 of 8 books", ViewsLogic.countLine(ViewRun(3, 8), "Book"))
        assertEquals("1 book", ViewsLogic.countLine(ViewRun(1, 1), "Book"))
    }

    @Test fun newNoteNotebookFollowsTheViewThenTheDefault() {
        assertEquals("n2", ViewsLogic.newNoteNotebook(q(ViewCond("notebook", "eq", JsonPrimitive("n2"))), nbs))
        assertNull(ViewsLogic.newNoteNotebook(q(), nbs))                    // two notebooks default to Book: ambiguous
        assertEquals("n1", ViewsLogic.newNoteNotebook(q(), nbs.take(2)))    // exactly one: use it
        assertNull(ViewsLogic.newNoteNotebook(ViewQuery("t9", emptyList(), emptyList()), nbs))
    }

    @Test fun sameQueryIgnoresNumberSpelling() {
        assertTrue(ViewsLogic.sameQuery(q(ViewCond("r", "gte", JsonPrimitive(4.0))), q(ViewCond("r", "gte", JsonPrimitive(4)))))
        assertFalse(ViewsLogic.sameQuery(q(ViewCond("r", "gte", JsonPrimitive(4))), q(ViewCond("r", "gte", JsonPrimitive(5)))))
    }

    @Test fun cardIsTitleMetaThenExtras() {
        val cols = ViewsLogic.allColumns(book)
        val r = row(mapOf("a" to JsonPrimitive("Susanna Clarke"), "s" to JsonPrimitive("o2"), "r" to JsonPrimitive(4.0), "p" to JsonPrimitive(272), "d" to JsonPrimitive("2026-12-01")), listOf("fiction"))
        val c = ViewsLogic.card(r, cols, ViewRun(1, 1), nbs, today, L)
        assertEquals("Piranesi", c.title)
        assertTrue(c.meta.first() == "Susanna Clarke"); assertTrue("Dec 1" in c.meta)
        assertTrue(c.extras.any { it is ViewCell.Choice }); assertTrue(c.extras.contains(ViewCell.Stars(4)))
        assertTrue(c.extras.any { it is ViewCell.Number && it.label == "Pages" })
        assertTrue(c.extras.contains(ViewCell.Tag("#fiction")))
    }

    @Test fun emptyValuesMakeNoCells() {
        val cols = ViewsLogic.allColumns(book)
        val c = ViewsLogic.card(row(), cols, ViewRun(1, 1), nbs, today, L)
        assertTrue(c.extras.isEmpty())
    }

    @Test fun ratingStoredAsDecimalStillShowsStars() {
        val rc = ViewsLogic.allColumns(book).first { it.id == "r" }
        assertEquals(listOf<ViewCell>(ViewCell.Stars(5)), ViewsLogic.cells(row(mapOf("r" to JsonPrimitive(5.0))), rc, ViewRun(1, 1), nbs, today, L))
    }

    @Test fun repositoryKeepsDraftsAndClearsOnSave() = runTest {
        val saved = SavedView("v1", "Shelf", q(), buildJsonObject { }, 0, 0, 3)
        val remote = object : ViewsRemote {
            override suspend fun list() = listOf(saved)
            override suspend fun create(name: String, query: ViewQuery, layout: JsonObject) = saved.copy(id = "v2", name = name)
            override suspend fun update(id: String, name: String?, query: ViewQuery?, layout: JsonObject?) = saved.copy(name = name ?: saved.name)
            override suspend fun delete(id: String) {}
            override suspend fun run(query: ViewQuery, limit: Int, offset: Int) = ViewRun(1, 1)
        }
        val repo = ViewsRepository(remote)
        repo.refresh(); assertEquals(3, repo.byId("v1")!!.count)
        repo.keepDraft("v1", ViewDraft(q(), buildJsonObject { })); assertNotNull(repo.draft("v1"))
        repo.update("v1", query = q()); assertNull(repo.draft("v1"))
        assertEquals(3, repo.byId("v1")!!.count)           // the count survives a patch reply
        repo.create(" New ", q(), buildJsonObject { }); assertEquals("New", repo.byId("v2")!!.name)
        repo.delete("v1"); assertNull(repo.byId("v1"))
        repo.reset(); assertTrue(repo.state.value.list.isEmpty())
    }

    @Test fun apiParsesViewFixturesAndSendsTheRightRoutes() = runTest {
        val server = MockWebServer().apply { start() }
        try {
            val s = Session(server.url("/").toString().trimEnd('/'), "gnk_k", "demo", "Demo", "cookie123")
            val api = AppApi(okhttp3.OkHttpClient())
            fun fx(n: String) = (java.io.File("docs/fixtures/$n").takeIf { it.isFile } ?: java.io.File("../docs/fixtures/$n")).readText()
            fun json(b: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(b).build()
            server.enqueue(json(fx("views.json"))); server.enqueue(json(fx("viewrun.json")))
            val views = api.views(s)
            assertEquals(listOf("Bookshelf", "Reading now"), views.map { it.name }); assertEquals(8, views[0].count)
            val run = api.runQuery(s, views[0].query)
            assertEquals(8, run.total); assertEquals(8, run.rows.size)
            assertEquals("GET", server.takeRequest().method)
            val r = server.takeRequest()
            assertEquals("/api/query", r.url.encodedPath)
            assertTrue(r.body!!.utf8().contains("\"type_id\""))
            server.enqueue(json(fx("views.json").let { Json.parseToJsonElement(it).jsonObject["views"]!!.jsonArray[0].toString() }))
            api.updateView(s, views[0].id, name = "Shelf")
            val p = server.takeRequest()
            assertEquals("PATCH", p.method); assertEquals("/api/views/${views[0].id}", p.url.encodedPath)
            assertEquals("""{"name":"Shelf"}""", p.body!!.utf8())
        } finally { server.close() }
    }
    // --- the board ---

    private val reading = PropDef("s", "Status", "choice", options = listOf(PropOption("o0", "To read", "plain"), PropOption("o2", "Reading", "accent"), PropOption("o1", "Done", "strong")))
    private fun brow(id: String, status: String?, vararg extra: Pair<String, JsonElement>) =
        ViewRow(id, id, "n1", 0, false, emptyList(), (status?.let { mapOf("s" to JsonPrimitive(it)) } ?: emptyMap()) + extra)

    @Test fun boardColumnsFollowOptionOrderAndAddNoValueOnlyWhenNeeded() {
        val rows = listOf(brow("a", "o1"), brow("b", "o0"), brow("c", "o1"))
        val cols = ViewsLogic.boardColumns(rows, reading)
        assertEquals(listOf("To read", "Reading", "Done"), cols.map { it.label })
        assertEquals(listOf(1, 0, 2), cols.map { it.rows.size })
        val loose = ViewsLogic.boardColumns(rows + brow("d", null) + brow("e", "gone"), reading)
        assertEquals("No Status", loose.first().label); assertNull(loose.first().id); assertEquals(listOf("d", "e"), loose.first().rows.map { it.id })
    }

    @Test fun boardLayoutHasNoColumnsAndIsRecognised() {
        val l = ViewsLogic.boardLayout("s")
        assertTrue(ViewsLogic.isBoard(l)); assertEquals(emptyList<String>(), ViewsLogic.columnIds(l)); assertEquals("s", (l["group_by"] as JsonPrimitive).content)
        assertFalse(ViewsLogic.isBoard(ViewsLogic.defaultLayout(book)))
        assertEquals("s", ViewsLogic.groupProp(l, book)?.id)
        assertNull(ViewsLogic.groupProp(ViewsLogic.boardLayout("a"), book)) // a text property is not a choice
        assertEquals(listOf("s"), ViewsLogic.choiceProps(book).map { it.id })
    }

    @Test fun cardPropsDefaultToTheFirstTwoThatAreNotTheGroup() {
        val l = ViewsLogic.boardLayout("s")
        assertEquals(listOf("a", "r"), ViewsLogic.cardProps(l, book, status).map { it.id })
        val own = ViewsLogic.boardLayout("s", listOf("p"))
        assertEquals(listOf("p"), ViewsLogic.cardProps(own, book, status).map { it.id })
    }

    @Test fun boardCardShowsLeadThenStarsThenFoot() {
        val run = ViewRun()
        val r = brow("a", "o1", "a" to JsonPrimitive("Richard Powers"), "r" to JsonPrimitive(4.0), "d" to JsonPrimitive("2026-11-12"))
        val c = ViewsLogic.boardCard(r, listOf(author, rating, started), run, today, L)
        assertEquals("Richard Powers", c.lead); assertEquals(4, c.stars); assertEquals(listOf("Started Nov 12"), c.foot)
        val bare = ViewsLogic.boardCard(brow("b", "o1"), listOf(author, rating), run, today, L)
        assertNull(bare.lead); assertNull(bare.stars); assertTrue(bare.foot.isEmpty())
    }

    @Test fun onlyOwnersAndEditorsCanMoveACard() {
        val notes = listOf(NoteSummary("a", "n1", role = "viewer"), NoteSummary("b", "n1", role = "editor"), NoteSummary("c", null, role = "owner"))
        val nbs = listOf(Notebook("n1", null, "Library", role = "viewer"), Notebook("n9", null, "Mine", role = "owner"))
        assertFalse(ViewsLogic.canMove(brow("a", null), notes, nbs))
        assertTrue(ViewsLogic.canMove(brow("b", null), notes, nbs))
        assertTrue(ViewsLogic.canMove(brow("c", null), notes, nbs))
        // Not in the tree: the notebook's role decides.
        assertFalse(ViewsLogic.canMove(brow("z", null), notes, nbs))
        assertTrue(ViewsLogic.canMove(ViewRow("z", "z", "n9"), notes, nbs))
        assertFalse(ViewsLogic.canMove(ViewRow("q", "q", null), notes, nbs))
    }

    @Test fun movingACardSetsOrClearsTheGroupValue() {
        val rows = listOf(brow("a", "o1"), brow("b", "o0"))
        assertEquals("o2", (ViewsLogic.withValue(rows, "a", reading, "o2")[0].props["s"] as JsonPrimitive).content)
        assertFalse("s" in ViewsLogic.withValue(rows, "a", reading, null)[0].props)
        assertEquals(rows[1], ViewsLogic.withValue(rows, "a", reading, "o2")[1])
    }

    @Test fun boardHintFollowsWidth() {
        assertEquals("Use \u22ee \u203a Move to to change a book's status.", ViewsLogic.boardHint("Book", status, true))
        assertEquals("Dragging a card to another column changes that book's status. Nothing else in the note changes.", ViewsLogic.boardHint("Book", status, false))
    }

    @Test fun backToATableKeepsItsColumnsOrUsesTheDefault() {
        assertEquals(listOf("a", "s"), ViewsLogic.columnIds(ViewsLogic.tableLayout(book, listOf("a", "s"))))
        assertEquals(ViewsLogic.defaultLayout(book), ViewsLogic.tableLayout(book, null))
    }
}
