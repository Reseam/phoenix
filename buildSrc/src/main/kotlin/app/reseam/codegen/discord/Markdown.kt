// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

private val HEADING = Regex("^(#{1,6}) (.+)$")
private val ROUTE_METHOD = Regex("""\bmethod="([A-Z]+)"""")
private val ROUTE_URL = Regex("""\burl="([^"]+)"""")
private val CELL_SPLIT = Regex("""(?<!\\)\|""")

/** A table's header and rows, cells trimmed and unescaped. */
class Table(val header: List<String>, val rows: List<List<String>>)

/** A REST route as its header names it. */
class RouteHeader(val method: String, val url: String)

/**
 * A heading, or a route header, which sits between `####` and `######`, and the lines under it up
 * to the next one. Lines in code fences are left out, since examples hold `#` and `|`.
 */
class Section(val page: Page, val index: Int, val level: Int, val title: String, val route: RouteHeader?, val lines: List<String>) {
    val slug = title.lowercase().replace(' ', '-')

    // The site suffixes a repeated anchor with its count, as `x`, `x-1`, `x-2`.
    val anchor by lazy { page.sections.take(index).count { it.slug == slug }.let { if (it == 0) slug else "$slug-$it" } }

    val tables: List<Table> by lazy { tables(lines) }

    val table get() = tables.firstOrNull()

    val parent get() = page.sections.take(index).lastOrNull { it.level < level }

    /** The sections nested under this one. */
    val children get() = page.sections.drop(index + 1).takeWhile { it.level > level }

    /** The text outside tables and `<Alert>` asides. */
    val prose: List<String> get() {
        var aside = false
        return lines.filter { line ->
            if (line.startsWith("<Alert")) aside = true
            val keep = !aside && !line.startsWith("|")
            if (line.startsWith("</Alert>")) aside = false
            keep
        }
    }

    override fun toString() = "${page.path}#$anchor"
}

/** A userdoccers page, by its path under `pages` without the extension, such as `resources/user`. */
class Page(val path: String, text: String) {
    val sections: List<Section> = buildList {
        var heading: Triple<Int, String, RouteHeader?>? = null
        val lines = mutableListOf<String>()
        var fenced = false
        val source = text.lines().iterator()
        fun close() = heading?.let { (level, title, route) -> add(Section(this@Page, size, level, title, route, lines.toList())) }
        while (source.hasNext()) {
            val line = source.next()
            if (line.startsWith("```")) fenced = !fenced
            if (fenced || line.startsWith("```")) continue
            val match = HEADING.matchEntire(line)
            when {
                line.startsWith("<RouteHeader") -> {
                    close()
                    var tag = line
                    while (!tag.trimEnd().endsWith(">")) tag += " " + source.next()
                    val title = generateSequence { source.next() }.takeWhile { it.trim() != "</RouteHeader>" }.joinToString(" ") { it.trim() }
                    heading = Triple(5, title, RouteHeader(ROUTE_METHOD.find(tag)!!.groupValues[1], ROUTE_URL.find(tag)!!.groupValues[1]))
                    lines.clear()
                }
                match != null -> {
                    close()
                    heading = Triple(match.groupValues[1].length, match.groupValues[2].trim(), null)
                    lines.clear()
                }
                else -> lines += line
            }
        }
        close()
    }

    fun section(anchor: String): Section? = sections.firstOrNull { it.anchor == anchor }

    override fun toString() = path
}

private fun tables(lines: List<String>): List<Table> = buildList {
    var at = 0
    while (at < lines.size) {
        if (lines[at].startsWith("|") && lines.getOrNull(at + 1)?.matches(Regex("""^\|\s*:?-.*""")) == true) {
            val rows = lines.drop(at + 2).takeWhile { it.startsWith("|") }
            add(Table(cells(lines[at]), rows.map(::cells)))
            at += rows.size + 2
        } else {
            at++
        }
    }
}

private val ESCAPE = Regex("""\\(.)""")

private fun cells(row: String) = row.trim().removePrefix("|").removeSuffix("|").split(CELL_SPLIT).map { it.trim().replace(ESCAPE, "$1") }
