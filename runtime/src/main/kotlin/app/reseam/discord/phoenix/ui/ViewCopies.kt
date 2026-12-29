// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

import app.reseam.discord.phoenix.Phoenix
import app.reseam.discord.phoenix.WireWriter
import app.reseam.discord.phoenix.wire

/**
 * The copies Views keeps in [tree], each the last children of its parent, by what made it and the view it was made for.
 * A copy is none of Discord's: it carries no id of what Discord shows, and takes only the events [listens] names, as
 * Phoenix takes no input for a view it never made.
 */
internal class ViewCopies(private val tree: ViewTree, private val listens: (View) -> List<String>) {
    private class Inserted(val parent: Int, val copy: Int)

    private val inserted = LinkedHashMap<Pair<Any, Int>, Inserted>()
    private val created = mutableListOf<Int>()
    private var nextCopy = FIRST_COPY

    fun made(maker: Any, anchor: Node) = (maker to anchor.id) in inserted

    fun insert(maker: Any, anchor: Node, parent: View, copy: Copy, out: WireWriter) {
        inserted[maker to anchor.id] = Inserted(parent.id, write(copy, out))
    }

    fun clear() = inserted.clear()

    fun dropAll(out: WireWriter) {
        inserted.values.forEach { delete(it.copy, out) }
        inserted.clear()
    }

    // Drops the copies made for [anchors], which Phoenix changed, maybe to show something else.
    fun drop(anchors: Set<Int>, out: WireWriter) {
        inserted.entries.removeIf { (key, inserted) -> (key.second in anchors).also { if (it) delete(inserted.copy, out) } }
    }

    // Drops copies whose view or parent is gone and moves the rest back behind Phoenix's children.
    fun keep(out: WireWriter) {
        inserted.entries.removeIf { (key, inserted) ->
            val gone = key.second !in tree.nodes || inserted.parent !in tree.nodes
            if (gone) delete(inserted.copy, out)
            gone
        }
        inserted.values.groupBy({ it.parent }, { it.copy }).forEach { (id, copies) ->
            val parent = tree.nodes.getValue(id)
            if (parent.children.takeLast(copies.size) != copies) tree.emit(ViewOp.Children(parent.id, parent.children.filter { it < FIRST_COPY } + copies), out)
        }
        created.forEach { id ->
            val events = tree.nodes[id]?.let { listens(View(tree, it)) }.orEmpty()
            if (events.isNotEmpty()) tree.emit(ViewOp.Update(id, mapOf(Phoenix.props.id("on") to wire(events, ::wire))), out)
        }
        created.clear()
    }

    private fun write(copy: Copy, out: WireWriter): Int {
        val source = copy.source
        val changes = ViewEdit().also { changes -> View(tree, source.node, changes).let { view -> copy.edit.edits.filter { it.first.matches(source) }.forEach { it.second(view) } } }
        val props = source.node.props - listOf("accessibilityId", "on").map(Phoenix.props::id).toSet() + changes.props
        val ids = (copy.children ?: source.children.map { Copy(it, copy.edit, null) }).map { write(it, out) }
        val id = nextCopy++
        tree.emit(ViewOp.Create(id, source.kind, props), out)
        if (ids.isNotEmpty()) tree.emit(ViewOp.Children(id, ids), out)
        created += id
        return id
    }

    // Java drops a deleted view's subtree with it, so only the mirror lists the subtree.
    private fun delete(copy: Int, out: WireWriter) {
        out.op(ViewOp.Delete(listOf(copy)))
        subtree(copy).forEach(tree.nodes::remove)
    }

    private fun subtree(id: Int): List<Int> = listOf(id) + tree.nodes[id]?.children.orEmpty().flatMap(::subtree)
}
