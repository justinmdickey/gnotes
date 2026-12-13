package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.*
import kotlinx.serialization.json.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One field a condition or a sort can be about: a property of the type, or a built-in (spec: properties-and-views.md, Phase 3). */
data class ViewField(val id: String, val name: String, val kind: String, val prop: PropDef? = null) {
    /** Number and rating columns sit to the right, as in the web table. */
    val numeric: Boolean get() = kind == "number" || kind == "rating"
}

/** A column of the table: a property id, or `tags`, `notebook`, `updated`. */
data class ViewColumn(val id: String, val name: String, val kind: String, val prop: PropDef? = null)

/** What one cell holds, in the shapes the table and the phone cards both draw. */
sealed interface ViewCell {
    /** Plain dim text: a text, date or link value, a notebook path or an edit date. */
    data class Meta(val text: String) : ViewCell
    data class Choice(val option: PropOption) : ViewCell
    data class Stars(val n: Int) : ViewCell
    /** A number keeps its label on a card ("Pages 688"). */
    data class Number(val label: String, val text: String) : ViewCell
    data class Tag(val text: String) : ViewCell
}

/** A row as a phone card: the title, a dim line of plain values, then pills, stars and numbers. */
data class ViewCard(val id: String, val title: String, val meta: List<String>, val extras: List<ViewCell>)

/** The editor for one condition while it is open. Only the parts that fit [field]'s kind are used. */
data class CondDraft(
    /** Index of the condition being changed; null for a new one. */
    val at: Int?,
    val field: String,
    val op: String,
    /** Text, number or tag as typed. */
    val text: String = "",
    val choices: List<String> = emptyList(),
    /** For dates: `on` (a calendar day), `today` or `days` (from today). */
    val mode: String = "on",
    val days: Int = 7,
    /** `YYYY-MM-DD`. */
    val date: String = "",
    val flag: Boolean = true,
    /** A note id (link) or a notebook id. */
    val ref: String? = null,
)

/** The result of turning a [CondDraft] into a condition: one or the other. */
data class Built(val cond: ViewCond?, val error: String?)

/** What the view screen shows and sends, kept out of the composables so it can be tested. */
object ViewsLogic {
    const val MAX_COLUMNS = 12
    const val MAX_CONDS = 10

    private val BUILTIN = listOf(
        ViewField("title", "Title", "title"), ViewField("tag", "Tag", "tag"), ViewField("notebook", "Notebook", "notebook"),
        ViewField("updated", "Edited", "updated"), ViewField("pinned", "Pinned", "pinned"),
    )

    /** A date range is two dates to a view: its start (the property's id) and its finish (`<id>.end`). */
    fun fields(type: NoteType?): List<ViewField> = type?.properties.orEmpty().flatMap {
        if (it.kind == "daterange") listOf(ViewField(it.id, "${it.name} (start)", "date", it), ViewField("${it.id}.end", "${it.name} (end)", "date", it))
        else listOf(ViewField(it.id, it.name, it.kind, it))
    } + BUILTIN

    val OPS: Map<String, List<String>> = mapOf(
        "text" to listOf("contains", "is", "empty", "not_empty"),
        "title" to listOf("contains", "is", "empty", "not_empty"),
        "number" to listOf("eq", "lt", "lte", "gt", "gte", "empty", "not_empty"),
        "rating" to listOf("eq", "lt", "lte", "gt", "gte", "empty", "not_empty"),
        "date" to listOf("is", "before", "after", "empty", "not_empty"),
        "updated" to listOf("is", "before", "after"),
        "choice" to listOf("is", "is_not", "empty", "not_empty"),
        "link" to listOf("is", "empty", "not_empty"),
        "tag" to listOf("is"),
        "notebook" to listOf("in"),
        "pinned" to listOf("is"),
    )

    private val WORDS = mapOf(
        "lt" to "is under", "gt" to "is over", "lte" to "is at most", "gte" to "is at least", "eq" to "is", "is" to "is",
        "is_not" to "is not", "contains" to "contains", "before" to "is before", "after" to "is after",
        "empty" to "is empty", "not_empty" to "is not empty", "in" to "is in",
    )

    fun opWord(op: String) = WORDS[op] ?: op
    fun needsValue(op: String) = op != "empty" && op != "not_empty"
    fun opsFor(kind: String) = OPS[kind] ?: emptyList()

    // --- what the question says ---

    private fun str(e: JsonElement?) = (e as? JsonPrimitive)?.contentOrNull

    /** "today", "3 days from now", "2 days ago", or the date. */
    fun relativeDate(v: String, locale: Locale = Locale.getDefault()): String {
        if (v == "today") return "today"
        val m = Regex("^today([+-])(\\d+)$").matchEntire(v) ?: return PropsLogic.formatDate(v, locale)
        val n = m.groupValues[2]
        return if (m.groupValues[1] == "+") "$n ${if (n == "1") "day" else "days"} from now" else "$n ${if (n == "1") "day" else "days"} ago"
    }

    /** The value of a condition in words: "30 min", "Reading or To read", "#work". */
    fun valueText(f: ViewField, c: ViewCond, links: Map<String, String>, notebooks: List<Notebook>, noteTitle: (String) -> String?, locale: Locale = Locale.getDefault()): String {
        val v = c.value ?: return ""
        return when (f.kind) {
            "number" -> (v as? JsonPrimitive)?.doubleOrNull?.let { PropsLogic.formatNumber(it, f.prop, locale) } ?: str(v).orEmpty()
            "rating" -> (v as? JsonPrimitive)?.doubleOrNull?.let { n -> val i = n.toInt(); "$i ${if (i == 1) "star" else "stars"}" } ?: str(v).orEmpty()
            "date", "updated" -> relativeDate(str(v).orEmpty(), locale)
            "choice" -> {
                val ids = if (v is JsonArray) v.mapNotNull { str(it) } else listOfNotNull(str(v))
                ids.joinToString(" or ") { id -> f.prop?.options?.firstOrNull { it.id == id }?.label ?: "Unknown" }
            }
            "link" -> str(v)?.let { links[it] ?: noteTitle(it) } ?: "a note"
            "tag" -> "#${str(v)}"
            "notebook" -> notebooks.firstOrNull { it.id == str(v) }?.name ?: "a notebook"
            "pinned" -> if ((v as? JsonPrimitive)?.booleanOrNull == true) "pinned" else "not pinned"
            else -> str(v).orEmpty()
        }
    }

    // --- sorting ---

    private val SORTS = mapOf(
        "title" to ("A to Z" to "Z to A"), "text" to ("A to Z" to "Z to A"), "updated" to ("Oldest first" to "Newest first"),
        "date" to ("Oldest first" to "Newest first"), "number" to ("Lowest first" to "Highest first"),
        "rating" to ("Lowest first" to "Highest first"), "choice" to ("Option order" to "Reverse order"),
    )

    fun sortable(fields: List<ViewField>) = fields.filter { it.kind in SORTS }
    fun sortWord(f: ViewField, dir: String): String = SORTS[f.kind]?.let { if (dir == "asc") it.first else it.second } ?: dir
    const val NEWEST = "Newest edit first"

    fun sortLabel(q: ViewQuery, fields: List<ViewField>): String {
        val s = q.sort.firstOrNull() ?: return NEWEST
        val f = fields.firstOrNull { it.id == s.field } ?: return NEWEST
        return "${f.name}, ${sortWord(f, s.dir)}"
    }

    // --- the question and the layout ---

    fun defaultLayout(type: NoteType?): JsonObject = layout(type?.properties.orEmpty().map { it.id }.take(11) + "tags")

    fun layout(columns: List<String>, base: JsonObject? = null): JsonObject = buildJsonObject {
        base?.forEach { (k, v) -> if (k != "columns" && k != "kind") put(k, v) }
        put("kind", base?.get("kind") ?: JsonPrimitive("table")); put("columns", JsonArray(columns.map(::JsonPrimitive)))
    }

    fun columnIds(layout: JsonObject): List<String> = (layout["columns"] as? JsonArray)?.mapNotNull { str(it) }.orEmpty()

    /** A new view starts over your first type (the one you use), with no conditions. */
    fun newQuery(type: NoteType) = ViewQuery(type.id, emptyList(), emptyList())

    /** Changing the type drops conditions and sorts whose field is not on the new one. */
    fun changeType(q: ViewQuery, to: NoteType): ViewQuery {
        val ok = (to.properties.map { it.id } + BUILTIN.map { it.id }).toSet()
        return ViewQuery(to.id, q.conds.filter { it.field.removeSuffix(".end") in ok }, q.sort.filter { it.field.removeSuffix(".end") in ok })
    }

    fun allColumns(type: NoteType?): List<ViewColumn> =
        type?.properties.orEmpty().map { ViewColumn(it.id, it.name, it.kind, it) } +
            listOf(ViewColumn("tags", "Tags", "tags"), ViewColumn("notebook", "Notebook", "notebook"), ViewColumn("updated", "Edited", "updated"))

    /** The chosen columns that exist on the type, in the layout's order. A Tags column nobody uses is left out. */
    fun columns(layout: JsonObject, type: NoteType?, rows: List<ViewRow>): List<ViewColumn> {
        val all = allColumns(type).associateBy { it.id }
        val anyTags = rows.any { it.tags.isNotEmpty() }
        return columnIds(layout).mapNotNull { all[it] }.filter { it.id != "tags" || anyTags }
    }

    /** Ticks or unticks one column; the order stays the type's order. Null when that would pass 12. */
    fun toggleColumn(layout: JsonObject, type: NoteType?, id: String): JsonObject? {
        val now = columnIds(layout)
        val on = id in now
        if (!on && now.size >= MAX_COLUMNS) return null
        val next = allColumns(type).map { it.id }.filter { if (it == id) !on else it in now }
        return layout(next, layout)
    }

    // --- one condition ---

    fun draftFor(f: ViewField, existing: ViewCond?, at: Int?, firstOwnNotebook: String? = null): CondDraft {
        val op = existing?.op ?: opsFor(f.kind).first()
        var d = CondDraft(at, f.id, op)
        val v = existing?.value
        if (existing == null) {
            return when (f.kind) {
                "pinned" -> d.copy(flag = true)
                "notebook" -> d.copy(ref = firstOwnNotebook)
                else -> d
            }
        }
        when (f.kind) {
            "text", "title", "tag" -> d = d.copy(text = str(v).orEmpty())
            "number", "rating" -> d = d.copy(text = (v as? JsonPrimitive)?.doubleOrNull?.let { if (it == it.toLong().toDouble()) it.toLong().toString() else it.toString() } ?: str(v).orEmpty())
            "date", "updated" -> {
                val s = str(v).orEmpty()
                val m = Regex("^today(?:([+-])(\\d+))?$").matchEntire(s)
                d = if (m != null) {
                    if (m.groupValues[1].isEmpty()) d.copy(mode = "today") else d.copy(mode = "days", days = m.groupValues[2].toInt() * if (m.groupValues[1] == "-") -1 else 1)
                } else d.copy(mode = "on", date = s)
            }
            "choice" -> d = d.copy(choices = if (v is JsonArray) v.mapNotNull { str(it) } else listOfNotNull(str(v)))
            "link", "notebook" -> d = d.copy(ref = str(v))
            "pinned" -> d = d.copy(flag = (v as? JsonPrimitive)?.booleanOrNull != false)
        }
        return d
    }

    /** Turns the editor into a condition, or says what is missing ("Give the condition a value"). */
    fun build(f: ViewField, d: CondDraft): Built {
        if (!needsValue(d.op)) return Built(ViewCond(f.id, d.op), null)
        val missing = Built(null, "Give the condition a value")
        val v: JsonElement = when (f.kind) {
            "text", "title" -> d.text.trim().takeIf { it.isNotEmpty() }?.let { JsonPrimitive(it) } ?: return missing
            "number", "rating" -> PropsLogic.parseNumber(d.text)?.let { n -> if (n == Math.rint(n) && Math.abs(n) < 1e15) JsonPrimitive(n.toLong()) else JsonPrimitive(n) } ?: return missing
            "date", "updated" -> when (d.mode) {
                "today" -> JsonPrimitive("today")
                "days" -> JsonPrimitive(if (d.days < 0) "today${d.days}" else "today+${d.days}")
                else -> d.date.takeIf { it.isNotBlank() }?.let { JsonPrimitive(it) } ?: return missing
            }
            "choice" -> when (d.choices.size) { 0 -> return missing; 1 -> JsonPrimitive(d.choices[0]); else -> JsonArray(d.choices.map(::JsonPrimitive)) }
            "link", "notebook" -> d.ref?.let { JsonPrimitive(it) } ?: return missing
            "tag" -> d.text.trim().removePrefix("#").lowercase().takeIf { it.isNotEmpty() }?.let { JsonPrimitive(it) } ?: return missing
            "pinned" -> JsonPrimitive(d.flag)
            else -> return missing
        }
        return Built(ViewCond(f.id, d.op, v), null)
    }

    /** Puts [c] at [at], or at the end; null when a view would pass 10 conditions. */
    fun withCond(q: ViewQuery, at: Int?, c: ViewCond): ViewQuery? {
        if (at == null) return if (q.conds.size >= MAX_CONDS) null else q.copy(conds = q.conds + c)
        return q.copy(conds = q.conds.mapIndexed { i, x -> if (i == at) c else x })
    }

    // --- is it changed ---

    private fun sameValue(a: JsonElement?, b: JsonElement?): Boolean {
        val x = a as? JsonPrimitive; val y = b as? JsonPrimitive
        if (x != null && y != null && !x.isString && !y.isString) {
            val p = x.doubleOrNull; val q = y.doubleOrNull
            if (p != null && q != null) return p == q
        }
        return a == b
    }

    /** True when two questions say the same thing (the server may hand a whole number back as 30.0). */
    fun sameQuery(a: ViewQuery, b: ViewQuery): Boolean =
        a.typeId == b.typeId && a.sort == b.sort && a.conds.size == b.conds.size &&
            a.conds.zip(b.conds).all { (x, y) -> x.field == y.field && x.op == y.op && sameValue(x.value, y.value) }

    // --- the sentence under the title ---

    private fun noun(typeName: String, n: Int) = typeName.lowercase().let { if (n == 1) it else "${it}s" }

    /** "8 books", or "3 of 8 books" when conditions cut the list. */
    fun countLine(run: ViewRun, typeName: String): String =
        if (run.total == run.typeTotal) "${run.total} ${noun(typeName, run.total)}" else "${run.total} of ${run.typeTotal} ${noun(typeName, run.typeTotal)}"

    /** New <type> goes where the view says: its notebook condition, else the one notebook you own that starts notes with this type, else the top. */
    fun newNoteNotebook(q: ViewQuery, notebooks: List<Notebook>): String? {
        q.conds.firstOrNull { it.field == "notebook" && str(it.value) != null }?.let { return str(it.value) }
        val own = notebooks.filter { it.role == "owner" && it.defaultTypeId == q.typeId }
        return if (own.size == 1) own[0].id else null
    }

    // --- rows ---

    fun shortDate(iso: String, today: LocalDate = LocalDate.now(), locale: Locale = Locale.getDefault()): String {
        val d = try { LocalDate.parse(iso) } catch (_: Exception) { return iso }
        return d.format(DateTimeFormatter.ofPattern(if (d.year == today.year) "MMM d" else "MMM d, yyyy", locale))
    }

    fun editedDate(ms: Long, zone: ZoneId = ZoneId.systemDefault(), today: LocalDate = LocalDate.now(), locale: Locale = Locale.getDefault()): String =
        shortDate(Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString(), today, locale)

    fun notebookPath(notebooks: List<Notebook>, id: String?): String = TasksLogic.place(notebooks, id).joinToString(" › ")

    /** What column [c] shows for [row]; nothing when the value is empty. */
    fun cells(row: ViewRow, c: ViewColumn, run: ViewRun, notebooks: List<Notebook>, today: LocalDate = LocalDate.now(), locale: Locale = Locale.getDefault()): List<ViewCell> {
        when (c.id) {
            "tags" -> return row.tags.map { ViewCell.Tag("#$it") }
            "notebook" -> return notebookPath(notebooks, row.notebookId).takeIf { it.isNotEmpty() }?.let { listOf(ViewCell.Meta(it)) }.orEmpty()
            "updated" -> return listOf(ViewCell.Meta(editedDate(row.updatedAt, today = today, locale = locale)))
        }
        val p = c.prop ?: return emptyList()
        val v = row.props[c.id] ?: return emptyList()
        if (v is JsonNull) return emptyList()
        return when (p.kind) {
            "number" -> (v as? JsonPrimitive)?.doubleOrNull?.let { listOf(ViewCell.Number(p.name, PropsLogic.formatNumber(it, p, locale))) }.orEmpty()
            "rating" -> (v as? JsonPrimitive)?.doubleOrNull?.toInt()?.coerceIn(0, 5)?.takeIf { it > 0 }?.let { listOf(ViewCell.Stars(it)) }.orEmpty()
            "date" -> str(v)?.takeIf { it.isNotEmpty() }?.let { listOf(ViewCell.Meta(shortDate(it, today, locale))) }.orEmpty()
            "daterange" -> PropsLogic.formatRange(PropsLogic.range(PropertyValue(p.id, p.name, "daterange", v)), today, locale)?.let { listOf(ViewCell.Meta(it)) }.orEmpty()
            "choice" -> p.options.firstOrNull { it.id == str(v) }?.let { listOf(ViewCell.Choice(it)) }.orEmpty()
            "link" -> {
                val ids = if (v is JsonArray) v.mapNotNull { str(it) } else listOfNotNull(str(v))
                ids.mapNotNull { run.links[it] }.joinToString(", ").takeIf { it.isNotEmpty() }?.let { listOf(ViewCell.Meta(it)) }.orEmpty()
            }
            else -> str(v)?.takeIf { it.isNotEmpty() }?.let { listOf(ViewCell.Meta(it)) }.orEmpty()
        }
    }

    /** One card per row, as the web's phone layout: plain values on one dim line, pills, stars and labelled numbers after it. */
    fun card(row: ViewRow, cols: List<ViewColumn>, run: ViewRun, notebooks: List<Notebook>, today: LocalDate = LocalDate.now(), locale: Locale = Locale.getDefault()): ViewCard {
        val all = cols.flatMap { cells(row, it, run, notebooks, today, locale) }
        return ViewCard(row.id, TreeLogic.displayTitle(row.title), all.filterIsInstance<ViewCell.Meta>().map { it.text }, all.filter { it !is ViewCell.Meta })
    }

    // --- the board (spec: properties-and-views.md, Phase 4) ---

    fun isBoard(layout: JsonObject) = str(layout["kind"]) == "board"

    /** The choice properties a board can group by. */
    fun choiceProps(type: NoteType?): List<PropDef> = type?.properties.orEmpty().filter { it.kind == "choice" }

    /** The property a board layout groups by, when it is still a choice property of the type. */
    fun groupProp(layout: JsonObject, type: NoteType?): PropDef? = choiceProps(type).firstOrNull { it.id == str(layout["group_by"]) }

    /** A board over [groupId]; the server wants no columns on it. */
    fun boardLayout(groupId: String, card: List<String> = emptyList()): JsonObject = buildJsonObject {
        put("kind", "board"); put("columns", JsonArray(emptyList())); put("group_by", groupId)
        if (card.isNotEmpty()) put("card", JsonArray(card.map(::JsonPrimitive)))
    }

    /** The properties on each card: what the layout lists, else the first two that are not the group. */
    fun cardProps(layout: JsonObject, type: NoteType?, group: PropDef): List<PropDef> {
        val props = type?.properties.orEmpty()
        val chosen = (layout["card"] as? JsonArray)?.mapNotNull { id -> props.firstOrNull { it.id == str(id) } }.orEmpty()
        return chosen.ifEmpty { props.filter { it.id != group.id }.take(2) }
    }

    /** One column of a board: [id] is the option id, null for "No <property>". */
    data class BoardColumn(val id: String?, val label: String, val style: String, val rows: List<ViewRow>)

    private fun optionOf(row: ViewRow, group: PropDef): String? = str(row.props[group.id])

    /** One column per option in the options' order; a first "No <property>" only when some rows have no (or a removed) option. */
    fun boardColumns(rows: List<ViewRow>, group: PropDef): List<BoardColumn> {
        val known = group.options.map { it.id }.toSet()
        val loose = rows.filter { optionOf(it, group).let { v -> v == null || v !in known } }
        return (if (loose.isEmpty()) emptyList() else listOf(BoardColumn(null, "No ${group.name}", "plain", loose))) +
            group.options.map { o -> BoardColumn(o.id, o.label, o.style, rows.filter { optionOf(it, group) == o.id }) }
    }

    /** What a board card shows under its title: a dim line of plain values, then pills-free foot items (stars, dates, numbers). */
    data class BoardCard(val id: String, val title: String, val lead: String?, val stars: Int?, val foot: List<String>)

    fun boardCard(row: ViewRow, props: List<PropDef>, run: ViewRun, today: LocalDate = LocalDate.now(), locale: Locale = Locale.getDefault()): BoardCard {
        fun text(p: PropDef): String? {
            val v = row.props[p.id] ?: return null
            if (v is JsonNull) return null
            return when (p.kind) {
                "number" -> (v as? JsonPrimitive)?.doubleOrNull?.let { PropsLogic.formatNumber(it, p, locale) }
                "date" -> str(v)?.takeIf { it.isNotEmpty() }?.let { shortDate(it, today, locale) }
                "daterange" -> PropsLogic.formatRange(PropsLogic.range(PropertyValue(p.id, p.name, "daterange", v)), today, locale)
                "choice" -> p.options.firstOrNull { it.id == str(v) }?.label
                "link" -> (if (v is JsonArray) v.mapNotNull { str(it) } else listOfNotNull(str(v))).mapNotNull { run.links[it] }.joinToString(", ")
                else -> str(v)
            }?.takeIf { it.isNotEmpty() }
        }
        fun stars(p: PropDef): Int? = if (p.kind != "rating") null else (row.props[p.id] as? JsonPrimitive)?.doubleOrNull?.let { Math.round(it).toInt().coerceIn(0, 5) }?.takeIf { it > 0 }
        val lead = props.firstOrNull()?.takeIf { it.kind != "rating" }?.let { text(it) }
        var n: Int? = null
        val foot = mutableListOf<String>()
        props.forEachIndexed { i, p ->
            if (p.kind == "rating") { stars(p)?.let { if (n == null) n = it } }
            else if (i > 0) text(p)?.let { foot += if (p.kind == "date") "${p.name} $it" else it }
        }
        return BoardCard(row.id, TreeLogic.displayTitle(row.title), lead, n, foot)
    }

    /** You can move a card when you can edit its note; the tree knows your role on every note you can see. */
    fun canMove(row: ViewRow, notes: List<NoteSummary>, notebooks: List<Notebook>): Boolean {
        val role = notes.firstOrNull { it.id == row.id }?.role ?: row.notebookId?.let { id -> notebooks.firstOrNull { it.id == id }?.role }
        return role == "owner" || role == "editor"
    }

    /** The rows with [rowId]'s group value set to [option] (null clears it): the card moves at once. */
    fun withValue(rows: List<ViewRow>, rowId: String, group: PropDef, option: String?): List<ViewRow> = rows.map {
        if (it.id != rowId) it else it.copy(props = if (option == null) it.props - group.id else it.props + (group.id to JsonPrimitive(option)))
    }

    /** The line above or below a board: how to change the status of a card. */
    fun boardHint(typeName: String, group: PropDef, narrow: Boolean): String {
        val t = typeName.lowercase(); val g = group.name.lowercase()
        return if (narrow) "Use \u22ee \u203a Move to to change a $t's $g."
        else "Dragging a card to another column changes that $t's $g. Nothing else in the note changes."
    }

    /** Table back from a board: the columns the table had, else the type's own. */
    fun tableLayout(type: NoteType?, columns: List<String>?): JsonObject = columns?.takeIf { it.isNotEmpty() }?.let { layout(it) } ?: defaultLayout(type)
}
