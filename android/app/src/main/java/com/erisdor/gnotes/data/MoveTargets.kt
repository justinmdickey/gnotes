package com.erisdor.gnotes.data

import com.erisdor.gnotes.model.Notebook

/** The notebooks something can be moved into, in tree order with their depth. A notebook can't move into itself or what's inside it. */
object MoveTargets {
    data class Target(val id: String?, val label: String, val depth: Int)

    fun list(notebooks: List<Notebook>, movingNotebook: String?): List<Target> {
        val writable = notebooks.filter { it.role == "owner" || it.role == "editor" }
        val out = mutableListOf(Target(null, "Notes (top level)", 0))
        fun walk(parent: String?, depth: Int) {
            for (nb in writable.filter { it.parentId == parent }.sortedBy { it.name.lowercase() }) {
                if (nb.id == movingNotebook) continue
                out += Target(nb.id, nb.name, depth)
                walk(nb.id, depth + 1)
            }
        }
        // Notebooks shared into the tree whose parent you can't see still need a place: they hang from the top.
        walk(null, 0)
        val seen = out.mapNotNull { it.id }.toSet()
        val byId = writable.associateBy { it.id }
        writable.filter { it.id !in seen && it.id != movingNotebook && it.parentId !in byId }.forEach { out += Target(it.id, it.name, 0); walk(it.id, 1) }
        return out
    }
}
