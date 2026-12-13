// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

import app.reseam.discord.phoenix.Phoenix
import app.reseam.discord.phoenix.WireValue

/**
 * One of Java's views as Phoenix built it, its props typed properties (ViewProps.kt). A view an edit
 * hands over takes changes: setting a prop changes the view, and reading it sees the change.
 */
class View internal constructor(private val tree: ViewTree, internal val node: Node, private val edit: ViewEdit? = null) {
    val id get() = node.id

    val kind get() = node.kind

    val parent get() = node.parent?.let(tree.nodes::get)?.let { View(tree, it) }

    val children get() = node.children.mapNotNull(tree.nodes::get).map { View(tree, it) }

    val props: Map<String, WireValue> get() = node.props.mapKeys { (id, _) -> Phoenix.props.name(id) ?: "#$id" }

    // Phoenix's value of the prop, or this edit's change to it.
    fun prop(name: String): WireValue? = Phoenix.props.id(name).let { id -> edit?.props?.get(id) ?: node.own(id) }

    fun set(name: String, value: WireValue) {
        (edit ?: error("view $id changes only inside an edit")).props[Phoenix.props.id(name)] = value
    }

    fun find(match: ViewMatch): View? = children.firstNotNullOfOrNull { if (match.matches(it)) it else it.find(match) }

    fun findAll(match: ViewMatch): List<View> = children.flatMap { listOfNotNull(it.takeIf(match.matches)) + it.findAll(match) }

    val ancestors get() = generateSequence(parent) { it.parent }

    // Whether Views made it rather than Phoenix.
    val copied get() = id >= FIRST_COPY

    val previous get() = sibling(-1)

    val next get() = sibling(1)

    private fun sibling(offset: Int) = parent?.children?.let { siblings -> siblings.getOrNull(siblings.indexOfFirst { it.id == id } + offset) }

    // A list draws a window of its rows, the first of them at row [first]; row events name rows by index.
    fun row(index: Int): View? = children.getOrNull(index - (first ?: 0))
}

// View records key their fields by view prop, not by bridge name.
fun WireValue.field(name: String): WireValue? = (this as WireValue.Record).fields[Phoenix.props.id(name)]

internal fun WireValue.Record.setField(name: String, value: WireValue) {
    fields[Phoenix.props.id(name)] = value
}

// A copy of this view record with one field set.
fun WireValue.with(name: String, value: WireValue) =
    WireValue.Record(LinkedHashMap((this as WireValue.Record).fields).apply { put(Phoenix.props.id(name), value) })

fun record(vararg fields: Pair<String, WireValue>) =
    WireValue.Record(fields.associateTo(linkedMapOf()) { (name, value) -> Phoenix.props.id(name) to value })

// Phoenix numbers its views from 1, so copies take ids it never reaches.
internal const val FIRST_COPY = 1 shl 30
