// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

import app.reseam.discord.phoenix.Phoenix
import app.reseam.discord.phoenix.WireValue
import app.reseam.discord.phoenix.WireWriter

internal class Node(val id: Int, val kind: String) {
    val props = HashMap<Int, WireValue>()

    // Phoenix's own values of the props edits replaced, null where Phoenix never set one.
    val replaced = HashMap<Int, WireValue?>()
    var children: List<Int> = emptyList()
    var parent: Int? = null

    // Java forgets a deleted view's children, so after a revive edits of them start from none.
    var revived = false

    fun own(id: Int): WireValue? = if (id in replaced) replaced[id] else props[id]
}

// Exits last under a second, so this is far more than play at once.
private const val MAX_LEAVING = 64

/** Java's view tree as Phoenix builds it, kept from the ops it sends. */
internal class ViewTree {
    val nodes = HashMap<Int, Node>()

    // The views each delete dropped, by the first of them, until their exit ends. Java tells of an exit it
    // never played only when Phoenix listens for it, so the oldest go once there are too many.
    private val leaving = object : LinkedHashMap<Int, List<Node>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<Node>>) = size > MAX_LEAVING
    }

    fun clear() {
        nodes.clear()
        leaving.clear()
    }

    // Java has let go of [view], whose exit is over.
    fun exited(view: Int) {
        leaving.remove(view)
    }

    /** Applies [op], returning the views it changed: their props, or their place among siblings. */
    fun apply(op: ViewOp): List<Node> = when (op) {
        is ViewOp.Create -> listOf(Node(op.node, op.kind).also { node ->
            node.props += op.props
            nodes[op.node] = node
        })
        is ViewOp.Update -> listOfNotNull(nodes[op.node]?.also { node ->
            node.props += op.props
            op.props.forEach { (id, value) -> if (id in node.replaced) node.replaced[id] = value }
        })
        is ViewOp.Children -> adopt(op.parent, op.children)
        is ViewOp.ChildEdits -> adopt(op.parent, edited(nodes[op.parent]?.takeUnless { it.revived }?.children.orEmpty(), op.edits))
        is ViewOp.Delete -> emptyList<Node>().also {
            val gone = op.nodes.mapNotNull(nodes::remove)
            gone.firstOrNull()?.takeIf { it.own(Phoenix.props.id("exitRevive")) == WireValue.Bool(true) }?.let { leaving[it.id] = gone }
        }
        is ViewOp.Revive -> leaving.remove(op.node).orEmpty().onEach {
            it.revived = true
            nodes[it.id] = it
        }
        is ViewOp.Root -> emptyList<Node>().also { if (op.node == NO_VIEW) clear() }
        is ViewOp.ScrollTo -> emptyList()
    }

    // Writes [op] to the batch Java gets and applies it here, for ops of our own.
    fun emit(op: ViewOp, out: WireWriter) {
        out.op(op)
        if (op is ViewOp.Update) nodes[op.node]?.props?.putAll(op.props) else apply(op)
    }

    // The views of [changed] still here and the views around them, whose queries can look into what changed.
    fun withAncestors(changed: List<Node>): List<Node> {
        val found = LinkedHashSet<Node>()
        changed.filter { nodes[it.id] === it }.forEach { node ->
            var next: Node? = node
            while (next != null && found.add(next)) next = next.parent?.let(nodes::get)
        }
        return found.toList()
    }

    private fun adopt(parent: Int, children: List<Int>): List<Node> {
        nodes[parent]?.let {
            it.children = children
            it.revived = false
        }
        children.forEach { nodes[it]?.parent = parent }
        return (listOf(parent) + children).mapNotNull(nodes::get)
    }

    // Each edit keeps some old children, drops some and inserts new ones; old children left over stay.
    private fun edited(old: List<Int>, edits: List<ChildEdit>): List<Int> = buildList {
        var at = 0
        edits.forEach { edit ->
            addAll(old.subList(at, at + edit.keep))
            at += edit.keep + edit.skip
            addAll(edit.inserted)
        }
        addAll(old.subList(at, old.size))
    }
}
