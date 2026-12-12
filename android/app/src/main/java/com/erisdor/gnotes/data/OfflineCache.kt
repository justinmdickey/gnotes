package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Note
import com.erisdor.gnotes.model.Tree
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The copy of the notebook tree and of each opened note (its text and the version that text was read at), kept in files so notes
 * open with no connection. One JSON file per note under `notes/`, the tree as `tree.json`; the files' modified times are the
 * "last opened" order, and only the newest [cap] notes are kept. Nothing is written unless the cache is [bind]-bound to a signed-in
 * user, and [clear] (sign-out) deletes everything and unbinds, so a request that finishes after sign-out cannot bring a note back.
 *
 * A note and its version are always written together from one server answer: text and version that don't belong together would
 * make the next save diff against the wrong base.
 */
class OfflineCache(
    private val dir: File,
    private val cap: Int = 200,
    /** Milliseconds; injected so a test can order opens without sleeping. */
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val lock = Any()
    private var owner: String? = null
    private val notes get() = File(dir, "notes")

    /** Ties the cache to [who] (server + user). A copy made for somebody else is deleted first. */
    fun bind(who: String) = synchronized(lock) {
        val stored = File(dir, "owner").takeIf { it.exists() }?.readText()
        if (stored != null && stored != who) wipe()
        dir.mkdirs()
        if (stored != who) write(File(dir, "owner"), who)
        owner = who
    }

    /** Sign-out: everything goes and nothing more is accepted until the next [bind]. */
    fun clear() = synchronized(lock) { owner = null; wipe() }

    private fun wipe() { dir.deleteRecursively() }

    fun putTree(t: Tree) { synchronized(lock) {
        if (owner == null) return
        write(File(dir, "tree.json"), json.encodeToString(Tree.serializer(), t))
    } }

    fun tree(): Tree? = synchronized(lock) tree@{
        if (owner == null) return@tree null
        read(File(dir, "tree.json"))?.let { decode(Tree.serializer(), it) }
    }

    fun putNote(n: Note) { synchronized(lock) {
        if (owner == null || !ok(n.id)) return
        val f = File(notes, "${n.id}.json")
        write(f, json.encodeToString(Note.serializer(), n))
        f.setLastModified(now())
        val all = notes.listFiles { x -> x.name.endsWith(".json") } ?: return
        if (all.size > cap) all.sortedBy { it.lastModified() }.take(all.size - cap).forEach { it.delete() }
    } }

    fun note(id: String): Note? = synchronized(lock) note@{
        if (owner == null || !ok(id)) return@note null
        val f = File(notes, "$id.json")
        val n = read(f)?.let { decode(Note.serializer(), it) }
        if (n != null) f.setLastModified(now())
        n
    }

    fun remove(id: String) { synchronized(lock) { if (ok(id)) File(notes, "$id.json").delete() } }

    /** How many notes are kept. */
    fun size(): Int = synchronized(lock) { notes.listFiles { x -> x.name.endsWith(".json") }?.size ?: 0 }

    private fun ok(id: String) = id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    private fun read(f: File): String? = try { if (f.exists()) f.readText() else null } catch (_: Exception) { null }

    private fun <T> decode(s: kotlinx.serialization.KSerializer<T>, text: String): T? = try { json.decodeFromString(s, text) } catch (_: Exception) { null }

    /** Whole file or none: a crash mid-write leaves the old copy. A full disk just means no cache. */
    private fun write(f: File, text: String) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Exception) { }
    }
}
