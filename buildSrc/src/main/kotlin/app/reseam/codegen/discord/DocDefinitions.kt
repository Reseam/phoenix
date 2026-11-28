// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import kotlinx.serialization.json.JsonPrimitive

internal fun DocReader.definition(section: Section, name: String): Definition {
    val table = section.table!!
    if (isEnum(table)) return constants(name, table).also { variants(section, table) }
    val base = extended(section).orEmpty()
    return Definition.Object(name, base + extension(base, properties(section, table)))
}

// An object the docs give as another plus extra fields: "[Lobby](link) objects received over the Gateway have ...".
private fun DocReader.extended(section: Section): List<Property>? {
    if (!section.title.endsWith(EXTRA_FIELDS)) return null
    val heading = section.parent!!
    val base = heading.prose.firstOrNull { it.isNotBlank() }?.let { LINK.find(it) }?.takeIf { it.range.first == 0 }
        ?: throw DocError("$heading names no object it extends")
    return fields(dataSection(target(base, heading.page), partial = false))
}

// An enum whose names link to structures, as component types do, makes each of them a type too.
private fun DocReader.variants(section: Section, table: Table) = table.rows.map { clean(it[1]) }
    .filter { LINK.matchEntire(it)?.let { link -> link.groupValues[2].ifEmpty { link.groupValues[3] }.startsWith("#") } == true }
    .forEach { link -> attempt("$section $link") { reference(link, partial = false, section.page) } }

internal fun constants(name: String, table: Table): Definition.Constants {
    val rows = table.rows.filterNot { it[0].startsWith("~~") }.map { row -> clean(row[0]) to clean(row[1]) }
    val numbers = rows.map { (value, _) -> number(value) }
    if (table.header[1] != "Name" || null in numbers) {
        return Definition.Constants(name, Scalar.STRING, rows.map { (value, _) -> value.removeSurrounding("`").let { it to JsonPrimitive(it) } }, flags = false)
    }
    val values = rows.zip(numbers) { (_, label), number -> (LINK.matchEntire(label)?.groupValues?.get(1) ?: label) to JsonPrimitive(number) }
    return Definition.Constants(name, Scalar.LONG, values, flags = rows.all { (value, _) -> "<<" in value })
}
