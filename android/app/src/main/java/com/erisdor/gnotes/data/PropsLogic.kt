package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.NoteType
import com.erisdor.gnotes.model.PropDef
import com.erisdor.gnotes.model.PropertyValue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** A note linked from a link property. */
data class LinkRef(val id: String, val title: String)

/** One edit to a property: how it should look at once ([shown]) and what to send the server ([send], a JSON null clears it). */
data class PropChange(val shown: PropertyValue, val send: JsonElement)

/** What the property grid shows and sends, kept out of the composables so it can be tested (spec: properties-and-views.md, Phase 1). */
object PropsLogic {
    const val TEXT_MAX = 500

    fun isSet(v: PropertyValue): Boolean = when (val x = v.value) {
        null, JsonNull -> false
        is JsonPrimitive -> x.isString.not() || x.content.isNotEmpty()
        is JsonArray -> x.isNotEmpty()
        else -> true
    }

    fun text(v: PropertyValue): String? = (v.value as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

    fun number(v: PropertyValue): Double? = (v.value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

    /** Whole stars. A rating written by another client as 4.0 reads as 4, never as none. */
    fun rating(v: PropertyValue): Int {
        val n = (v.value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return 0
        return Math.round(n).toInt().coerceIn(0, 5)
    }

    /** A date range's start and finish as ISO days; an end left open is null. Both null when it holds neither. */
    data class DateRange(val start: String?, val end: String?) {
        val isEmpty get() = start == null && end == null
    }

    fun range(v: PropertyValue): DateRange {
        fun end(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
        return when (val x = v.value) {
            is JsonObject -> DateRange(end(x["start"]), end(x["end"]))
            is JsonArray -> DateRange(end(x.getOrNull(0)), end(x.getOrNull(1)))
            else -> DateRange(null, null)
        }
    }

    /** "Dec 3 → Dec 12", "Started Dec 3" (still going), "Finished Dec 12"; null when empty. Days of other years carry the year. */
    fun formatRange(r: DateRange, today: LocalDate = LocalDate.now(), locale: Locale = Locale.getDefault()): String? {
        fun day(iso: String): String = try {
            val d = LocalDate.parse(iso)
            val f = if (d.year == today.year) "MMM d" else "MMM d, yyyy"
            d.format(DateTimeFormatter.ofPattern(f, locale))
        } catch (_: Exception) { iso }
        val (a, b) = r
        return when {
            a != null && b != null -> "${day(a)} \u2192 ${day(b)}"
            a != null -> "Started ${day(a)}"
            b != null -> "Finished ${day(b)}"
            else -> null
        }
    }

    fun links(v: PropertyValue): List<LinkRef> {
        fun one(e: JsonElement): LinkRef? {
            val o = e as? JsonObject ?: return null
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return null
            return LinkRef(id, (o["title"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        }
        return when (val x = v.value) {
            is JsonArray -> x.mapNotNull(::one)
            is JsonObject -> listOfNotNull(one(x))
            else -> emptyList()
        }
    }

    /** "35 min", "$12", "1,200"; no unit shows the bare number. */
    fun formatNumber(n: Double, p: PropDef?, locale: Locale = Locale.getDefault()): String {
        val f = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 6 }
        val s = f.format(n)
        val unit = p?.unit?.takeIf { it.isNotEmpty() } ?: return s
        return if (p.unitBefore) "$unit$s" else "$s $unit"
    }

    /** "Dec 10, 2026", the web's short date; anything that isn't a date shows as it came. */
    fun formatDate(iso: String, locale: Locale = Locale.getDefault()): String =
        try { LocalDate.parse(iso).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)) } catch (_: Exception) { iso }

    /** The words for a value in the one-line summary and in read-only places; null when it is empty. */
    fun display(v: PropertyValue, def: PropDef?, locale: Locale = Locale.getDefault()): String? {
        if (!isSet(v)) return null
        return when (v.kind) {
            "rating" -> "★".repeat(rating(v)).ifEmpty { null }
            "number" -> number(v)?.let { formatNumber(it, def, locale) }
            "date" -> text(v)?.let { formatDate(it, locale) }
            "daterange" -> formatRange(range(v), locale = locale)
            "choice" -> text(v)
            "link" -> links(v).joinToString(", ") { it.title.ifBlank { "New Note" } }.ifEmpty { null }
            "text" -> text(v)
            else -> null
        }
    }

    class Chip(val text: String, val kind: String)

    /** The first [max] values that are set, as the small chips of the collapsed line (6.3). */
    fun summary(props: List<PropertyValue>, defs: List<PropDef>, max: Int = 3, locale: Locale = Locale.getDefault()): List<Chip> {
        val out = ArrayList<Chip>()
        for (v in props) {
            val t = display(v, defs.firstOrNull { it.id == v.id }, locale) ?: continue
            out += Chip(t, v.kind)
            if (out.size == max) break
        }
        return out
    }

    // --- changes ---

    private fun json(s: String) = JsonPrimitive(s)

    fun setText(v: PropertyValue, input: String): PropChange? {
        val t = input.trim().take(TEXT_MAX)
        if (t == (text(v) ?: "")) return null
        return if (t.isEmpty()) cleared(v) else PropChange(v.copy(value = json(t)), json(t))
    }

    /** Accepts a comma as the decimal mark; null for "not a number" is reported by [parseNumber] being null on non-blank input. */
    fun parseNumber(input: String): Double? = input.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

    fun setNumber(v: PropertyValue, n: Double?): PropChange? {
        if (n == number(v)) return null
        return if (n == null) cleared(v) else PropChange(v.copy(value = JsonPrimitive(n)), JsonPrimitive(n))
    }

    fun setDate(v: PropertyValue, iso: String?): PropChange? {
        if (iso == text(v)) return null
        return if (iso == null) cleared(v) else PropChange(v.copy(value = json(iso)), json(iso))
    }

    /** Sets both ends at once from the picker; either can be null. Both null clears. Sent as `{start, end}` with null for an open end. */
    fun setDateRange(v: PropertyValue, start: String?, end: String?): PropChange? {
        val now = range(v)
        if (now == DateRange(start, end)) return null
        if (start == null && end == null) return cleared(v)
        val obj = JsonObject(mapOf("start" to (start?.let(::json) ?: JsonNull), "end" to (end?.let(::json) ?: JsonNull)))
        return PropChange(v.copy(value = obj), obj)
    }

    /** Tapping the star that is already the rating clears it, as on the web. */
    fun setRating(v: PropertyValue, n: Int): PropChange? {
        val now = rating(v)
        if (n == now) return cleared(v).takeIf { now != 0 }
        return PropChange(v.copy(value = JsonPrimitive(n)), JsonPrimitive(n))
    }

    /** A choice goes to the server by its option's id, so a renamed label can't miss. */
    fun setChoice(v: PropertyValue, def: PropDef?, optionId: String?): PropChange? {
        if (optionId == null) return cleared(v).takeIf { isSet(v) }
        if (optionId == v.optionId) return null
        val label = def?.options?.firstOrNull { it.id == optionId }?.label ?: return null
        return PropChange(v.copy(value = json(label), optionId = optionId), json(optionId))
    }

    fun setLinks(v: PropertyValue, def: PropDef?, next: List<LinkRef>): PropChange? {
        val multi = def?.multi ?: v.multi
        val kept = if (multi) next.distinctBy { it.id }.take(50) else next.take(1)
        if (kept == links(v)) return null
        if (kept.isEmpty()) return cleared(v)
        val shown = if (multi) JsonArray(kept.map { link(it) }) else link(kept[0])
        val send = if (multi) JsonArray(kept.map { json(it.id) }) else json(kept[0].id)
        return PropChange(v.copy(value = shown), send)
    }

    private fun link(l: LinkRef) = JsonObject(mapOf("id" to json(l.id), "title" to json(l.title)))

    private fun cleared(v: PropertyValue) = PropChange(v.copy(value = null, optionId = null), JsonNull)

    /** A note's values as the grid lists them: the type's properties in its order, with `null` for any the note has no value for. */
    fun align(type: NoteType?, props: List<PropertyValue>): List<PropertyValue> {
        if (type == null) return props
        val byId = props.associateBy { it.id }
        return type.properties.map { d -> byId[d.id] ?: PropertyValue(d.id, d.name, d.kind, multi = d.multi) }
    }

    /** Types you can pick for a note: your live types, plus the one it has now even when it is someone else's. */
    fun pickable(all: List<NoteType>, current: String?): List<NoteType> =
        all.filter { !it.deleted && (it.mine || it.id == current) }.sortedWith(compareBy({ it.position }, { it.name.lowercase() }))

    /** "Time · Serves · Source": the second line of a type in the picker. */
    fun propSummary(t: NoteType): String = t.properties.joinToString(" · ") { it.name }

    /** Notes a link can point at: not the note itself, not ones already linked, matched by title words. */
    fun linkCandidates(notes: List<Pair<String, String>>, self: String, taken: Set<String>, query: String, limit: Int = 40): List<Pair<String, String>> {
        val q = query.trim().lowercase()
        return notes.asSequence().filter { (id, title) -> id != self && id !in taken && (q.isEmpty() || title.lowercase().contains(q)) }.take(limit).toList()
    }
}
