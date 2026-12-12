// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

// Discord names its host calls by position: the id is the index, with gaps left blank. This builds
// such a table from id-to-name pairs so a test can keep using the ids its frames carry.
fun positional(vararg entries: Pair<Int, String>): Array<String> {
    val table = Array(entries.maxOf { it.first } + 1) { "" }
    entries.forEach { (id, name) -> table[id] = name }
    return table
}
