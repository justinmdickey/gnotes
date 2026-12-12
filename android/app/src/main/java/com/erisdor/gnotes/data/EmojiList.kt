package com.erisdor.gnotes.data

import android.icu.lang.UCharacter
import android.icu.lang.UProperty

/**
 * The emoji the picker offers, read from the phone's own Unicode data (no list shipped in the app): every emoji character with its Unicode
 * name ("GRINNING FACE"), which is what the search matches. Skin-tone, flag-letter and keycap parts are left out; what draws them is the
 * phone's emoji font.
 */
object EmojiList {
    data class Emoji(val text: String, val name: String)

    /** Code point ranges, in the order the picker shows them: faces first. */
    private val RANGES = listOf(
        0x1F600..0x1F64F, 0x1F900..0x1F9FF, 0x1F440..0x1F4FF, 0x2764..0x2764, 0x1F300..0x1F3FA, 0x1F500..0x1F5FF, 0x1F680..0x1F6FF,
        0x1FA70..0x1FAFF, 0x2600..0x27BF, 0x2B00..0x2BFF, 0x1F000..0x1F2FF, 0x203C..0x25FF, 0x1F650..0x1F67F,
    )

    val all: List<Emoji> by lazy { build() }

    private fun build(): List<Emoji> {
        val seen = HashSet<Int>()
        val out = ArrayList<Emoji>()
        for (r in RANGES) for (cp in r) {
            if (!seen.add(cp) || cp in 0x1F3FB..0x1F3FF || cp in 0x1F1E6..0x1F1FF) continue
            if (!UCharacter.hasBinaryProperty(cp, UProperty.EMOJI)) continue
            val name = UCharacter.getName(cp)?.lowercase() ?: continue
            val pres = UCharacter.hasBinaryProperty(cp, UProperty.EMOJI_PRESENTATION)
            out += Emoji(String(Character.toChars(cp)) + (if (pres || cp > 0xFFFF) "" else "️"), name)
        }
        return out
    }

    /** Emoji whose name has every word of [query] in it (a word may be the start of one); the whole list for a blank query. */
    fun search(list: List<Emoji>, query: String): List<Emoji> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return list
        return list.filter { e -> words.all { w -> e.name.split(' ', '-').any { it.startsWith(w) } || (w.length > 2 && e.name.contains(w)) } }
    }
}
