// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.ui.ViewOp
import app.reseam.discord.phoenix.ui.Views
import app.reseam.discord.phoenix.ui.op
import app.reseam.discord.phoenix.ui.viewOps

// Discord names its host calls by position: the id is the index, with gaps left blank. This builds
// such a table from id-to-name pairs so a test can keep using the ids its frames carry.
fun positional(vararg entries: Pair<Int, String>): Array<String> {
    val table = Array(entries.maxOf { it.first } + 1) { "" }
    entries.forEach { (id, name) -> table[id] = name }
    return table
}

internal fun batch(vararg ops: ViewOp) = WireWriter().apply { u8(1); ops.forEach { op(it) } }.bytes()

internal fun render(vararg ops: ViewOp) = batch(*ops).let { viewOps(Views.render(it, it.size)) }

internal fun viewOps(batch: ByteArray) = viewOps(batch, batch.size)

internal fun List<ViewOp>.updates(node: Int) = filterIsInstance<ViewOp.Update>().filter { it.node == node }.last().props
