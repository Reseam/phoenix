// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

private val FOOTNOTE = Regex("""\s*\^[^^]+\^""")
private val ANNOTATION = Regex("""\s*\*\*\([^)]*\)\*\*""")
private val SHIFT = Regex("""^(\d+) << (\d+)$""")
private val CODE_SPAN = Regex("`([^`]+)`")

internal fun isFields(table: Table) = table.header.size >= 2 && table.header[0] in setOf("Field", "Name") && table.header[1] == "Type"

internal fun isDefinition(table: Table) = isFields(table) || isEnum(table)

// Most enums head their values "Value"; a few string enums head them "Type".
internal fun isEnum(table: Table) = table.header.first() == "Value" || table.header.take(2) == listOf("Type", "Description")

internal fun baseName(title: String) = title.removeSuffix(" Object").removeSuffix(" Structure").split(Regex("[^A-Za-z0-9]+"))
    .filter(String::isNotEmpty).joinToString("") { it.replaceFirstChar(Char::uppercase) }

// A value cell's number, written plainly or as a shift, alone or as one of its code spans, as permissions pair hex with a shift.
internal fun number(cell: String): Long? = CODE_SPAN.findAll(cell).map { it.groupValues[1] }.toList().ifEmpty { listOf(cell) }
    .map { it.removeSurrounding("(", ")") }
    .firstNotNullOfOrNull { it.toLongOrNull() ?: SHIFT.matchEntire(it)?.let { shift -> shift.groupValues[1].toLong() shl shift.groupValues[2].toInt() } }

internal fun clean(cell: String) = cell.replace(FOOTNOTE, "").replace(ANNOTATION, "").replace("~~", "").trim()

// Splits at [separator] where it isn't inside brackets or parentheses, so links and nested types stay whole.
internal fun split(text: String, separator: String): List<String> {
    val parts = mutableListOf<String>()
    var depth = 0
    var start = 0
    var at = 0
    while (at < text.length) {
        when (text[at]) {
            '[', '(' -> depth++
            ']', ')' -> depth--
        }
        if (depth == 0 && text.startsWith(separator, at)) {
            parts += text.substring(start, at)
            at += separator.length
            start = at
        } else {
            at++
        }
    }
    return parts + text.substring(start)
}
