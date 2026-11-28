// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

private val SCALARS = mapOf(
    "string" to Scalar.STRING,
    "snowflake" to Scalar.STRING,
    "ISO8601 timestamp" to Scalar.STRING,
    "ISO8601 datetime" to Scalar.STRING,
    "ISO8601 date" to Scalar.STRING,
    "integer" to Scalar.LONG,
    "float" to Scalar.DOUBLE,
    "number" to Scalar.DOUBLE,
    "boolean" to Scalar.BOOLEAN,
    "object" to Scalar.ANY,
    "any" to Scalar.ANY,
    "JSON value" to Scalar.ANY,
    "mixed (matches object field's type)" to Scalar.ANY,
)

private val REFERENCE = Regex("""^(partial )?(\[[^\]]+]\((?:<[^>]+>|[^)\s]+)\))(?:\[(.+)])?(?: (?:object|objects|enum|structure))?(?: \((?:integer|string|snowflake)\))?$""")
private val WIRE_NAME = Regex("^[A-Za-z0-9_]+$")
private const val FILE = "file contents"

internal fun DocReader.fields(section: Section): List<Property> {
    val table = section.table?.takeIf(::isFields) ?: throw DocError("$section has no field table")
    return properties(section, table)
}

// Multipart file parts, typed "file contents", carry no JSON, so they are listed rather than typed.
internal fun DocReader.properties(section: Section, table: Table) = table.rows
    .filterNot { it[0].startsWith("~~") }
    .filterNot { row -> (clean(row[1]).removePrefix("?") == FILE).also { if (it) untyped += "$section ${clean(row[0])}: a file part" } }
    .mapNotNull { row -> attempt("$section ${row[0]}") { property(row[0], row[1], row.getOrNull(2), section.page) } }
    .distinctBy { it.wireName }

private fun DocReader.property(field: String, type: String, description: String?, page: Page): Property {
    val name = clean(field).removeSurrounding("`")
    val wire = name.removeSuffix("?")
    if (!WIRE_NAME.matches(wire)) throw DocError("field name \"$field\"")
    val typed = typed(clean(type), page)
    return Property(wire, enumOf(typed, description, page) ?: typed, optional = name.endsWith("?"))
}

// A scalar whose description first links to an enum of the same kind holds that enum's values.
private fun DocReader.enumOf(typed: Typed, description: String?, page: Page): Typed? {
    val scalar = (typed.shape as? Shape.Of)?.scalar?.takeIf { it == Scalar.LONG || it == Scalar.STRING } ?: return null
    val link = description?.let(LINK_IN_TEXT::find) ?: return null
    // Descriptions also link to prose and other sites, which name no type.
    val section = try {
        target(link, page)
    } catch (e: DocError) {
        return null
    }
    val table = section.table?.takeIf(::isEnum) ?: return null
    if (constants(section.title, table).scalar != scalar) return null
    return typed.copy(shape = Shape.Ref(nameOf(section, section)))
}

// The type grammar of a Type cell: `?T`, `A | B`, `array[T]`, `map[K, V]`, a link, or a scalar.
internal fun DocReader.typed(text: String, page: Page): Typed {
    if (text.startsWith("?")) return typed(text.drop(1), page).copy(nullable = true)
    val variants = split(text, " | ")
    if (variants.size > 1) return union(variants.map { typed(it, page) })
    ERRATA[text]?.let { return typed(it, page) }
    if (text == "null") return Typed(Shape.Of(Scalar.ANY), true)
    if (text == "array") return Typed(Shape.ListOf(Shape.Of(Scalar.ANY)), false)
    SCALARS[text]?.let { return Typed(Shape.Of(it), false) }
    val shape = when {
        text.startsWith("array[") && text.endsWith("]") -> split(text.removeSurrounding("array[", "]"), ", ")
            .map { typed(it, page).shape }.distinct().let { Shape.ListOf(it.singleOrNull() ?: Shape.Of(Scalar.ANY)) }
        text.startsWith("map[") && text.endsWith("]") -> split(text.removeSurrounding("map[", "]"), ", ")
            .also { if (it.size != 2) throw DocError("map \"$text\"") }.let { Shape.MapOf(typed(it[1], page).shape) }
        else -> REFERENCE.matchEntire(text)?.let { match ->
            val generic = match.groupValues[3].ifEmpty { null }?.let { typed(it, page) }
            reference(match.groupValues[2], partial = match.groupValues[1].isNotEmpty(), page)
                .also { if (generic != null) untyped += "$page: \"$text\" holds its elements untyped" }
        } ?: throw DocError("type \"$text\"")
    }
    return Typed(shape, false)
}

private fun DocReader.union(variants: List<Typed>): Typed {
    val nullable = variants.any { it.nullable }
    val shapes = variants.map { it.shape }.filterNot { it == Shape.Of(Scalar.ANY) && nullable }.distinct()
    val shape = shapes.singleOrNull()
        ?: shapes.filterIsInstance<Shape.Ref>().takeIf { it.size == shapes.size && it.none { ref -> ref.schema in enums } }
            ?.let { refs -> Shape.Union(refs.map { it.schema }) }
        ?: Shape.Of(Scalar.ANY)
    return Typed(shape, nullable)
}
