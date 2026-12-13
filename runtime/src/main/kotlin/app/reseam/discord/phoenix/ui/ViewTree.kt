// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

import app.reseam.discord.phoenix.WireValue
import app.reseam.discord.phoenix.WireWriter

internal class Node(val id: Int, val kind: String) {
    val props = HashMap<Int, WireValue>()

    // Phoenix's own values of the props edits replaced, null where Phoenix never set one.
    val replaced = HashMap<Int, WireValue?>()
    var children: List<Int> = emptyList()
    var parent: Int? = null

    fun own(id: Int): WireValue? = if (id in replaced) replaced[id] else props[id]
}

/** Java's view tree as Phoenix builds it, kept from the ops it sends. */
internal class ViewTree {
    val nodes = HashMap<Int, Node>()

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
        is ViewOp.ChildEdits -> adopt(op.parent, edited(nodes[op.parent]?.children.orEmpty(), op.edits))
        is ViewOp.Delete -> emptyList<Node>().also { op.nodes.forEach(nodes::remove) }
        is ViewOp.ScrollTo -> emptyList()
    }

    // Writes [op] to the batch Java gets and applies it here, for ops of our own.
    fun emit(op: ViewOp, out: WireWriter) {
        out.op(op)
        if (op is ViewOp.Update) nodes[op.node]?.props?.putAll(op.props) else apply(op)
    }

    // [changed] and the views around them, whose queries can look into what changed.
    fun withAncestors(changed: List<Node>): List<Node> {
        val found = LinkedHashSet<Node>()
        changed.forEach { node ->
            var next: Node? = node
            while (next != null && found.add(next)) next = next.parent?.let(nodes::get)
        }
        return found.toList()
    }

    private fun adopt(parent: Int, children: List<Int>): List<Node> {
        nodes[parent]?.children = children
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
