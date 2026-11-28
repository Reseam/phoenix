// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

import app.reseam.discord.phoenix.WireValue

// The props an edit sets, by id.
internal class ViewEdit {
    val props = linkedMapOf<Int, WireValue>()
}

class CloneEdit internal constructor() {
    internal val edits = mutableListOf<Pair<ViewMatch, View.() -> Unit>>()

    fun edit(match: ViewMatch, edit: View.() -> Unit) {
        edits += match to edit
    }

    fun edit(view: View, edit: View.() -> Unit) = edit(ViewMatch { it.id == view.id }, edit)
}

/** A copy of [source] and its subtree with [edit]'s changes; [children], when given, take the place of the source's. */
class Copy internal constructor(internal val source: View, internal val edit: CloneEdit, internal val children: List<Copy>?)

fun copy(source: View, children: List<Copy>? = null, edit: CloneEdit.() -> Unit = {}) = Copy(source, CloneEdit().apply(edit), children)
