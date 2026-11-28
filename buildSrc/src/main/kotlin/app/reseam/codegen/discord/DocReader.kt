// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

internal val LINK = Regex("""^\[([^\]]+)]\((?:<([^>]+)>|([^)\s]+))\)""")
internal val LINK_IN_TEXT = Regex(LINK.pattern.removePrefix("^"))
private val TUPLE = "represented as an array of the following fields"
internal const val EXTRA_FIELDS = " Structure Extra Fields"

internal class DocError(message: String) : Exception(message)

/** The pages, and the structures and enums read from them as links reach them, each read once under one name. */
internal class DocReader(pages: List<Page>) {
    private val pages = pages.associateBy { it.path }

    // Names more than one page gives a structure or enum, which each such definition qualifies with its page.
    private val shared = pages.flatMap { page ->
        page.sections.filter { it.title.endsWith(" Object") || it.title.endsWith(" Structure") || it.table?.let(::isDefinition) == true }
            .map { baseName(it.title) to page.path }
    }.distinct().groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }.keys
    private val names = linkedMapOf<Section, String>()
    private val pending = ArrayDeque<Pair<Section, String>>()
    private val errors = mutableListOf<String>()

    val enums = mutableSetOf<String>()

    val untyped = mutableListOf<String>()

    fun page(path: String) = pages.getValue(path)

    // Reads every definition links reached, and those they reach in turn.
    fun definitions(): Map<String, Definition> {
        RUNTIME_DEFINITIONS.forEach { key ->
            attempt(key) {
                val (path, anchor) = key.split('#')
                val section = page(path).section(anchor) ?: throw DocError("no section #$anchor in $path")
                nameOf(section, section)
            }
        }
        val built = linkedMapOf<String, Definition>()
        while (pending.isNotEmpty()) {
            val (section, name) = pending.removeFirst()
            attempt("$section") { built[name] = definition(section, name) }
        }
        return built
    }

    fun checkRead() = check(errors.isEmpty()) { "userdoccers: ${errors.size} unreadable entries:\n" + errors.joinToString("\n") }

    fun reference(link: String, partial: Boolean, page: Page): Shape {
        val match = LINK.matchEntire(link)!!
        val url = match.groupValues[2].ifEmpty { match.groupValues[3] }
        PROSE_TYPES[key(url, page)]?.let { return it }
        val section = target(match, page)
        val data = dataSection(section, partial)
        if (data.prose.any { TUPLE in it }) {
            untyped += "$data: a positional array"
            return Shape.Of(Scalar.ANY)
        }
        return Shape.Ref(nameOf(data, if (data.title.startsWith("Partial ")) data else section))
    }

    // The section holding a link target's table: the target itself, or an object heading's first structure.
    fun dataSection(section: Section, partial: Boolean): Section {
        val base = section.title.removeSuffix(" Object")
        if (partial) section.children.firstOrNull { it.title == "Partial $base Structure" }?.let { return it }
        section.table?.let { table -> if (isDefinition(table)) return section }
        if (section.title.endsWith(" Object") || section.table == null) {
            section.children.firstOrNull { (it.title.endsWith(" Structure", ignoreCase = true) || it.title.endsWith(EXTRA_FIELDS)) && it.table?.let(::isFields) == true }
                ?.let { return it }
        }
        throw DocError("$section holds no structure or enum")
    }

    fun nameOf(data: Section, named: Section): String = names.getOrPut(data) {
        val base = baseName(named.title)
        val name = RENAMES["$named"] ?: if (base in shared) baseName(named.page.path.substringAfterLast('/')) + base else base
        names.entries.firstOrNull { it.value == name }?.let { throw DocError("$data and ${it.key} are both named $name") }
        if (isEnum(data.table!!)) enums += name
        pending += data to name
        name
    }

    fun target(link: MatchResult, page: Page): Section {
        val url = link.groupValues[2].ifEmpty { link.groupValues[3] }
        val (path, anchor) = key(url, page).split('#', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val target = pages[path] ?: throw DocError("link $url: no page $path")
        return target.section(anchor) ?: throw DocError("link $url: no section #$anchor in $path")
    }

    fun key(url: String, page: Page): String {
        if (!url.startsWith("#") && !url.startsWith("/")) throw DocError("external link $url")
        val path = url.substringBefore('#').trim('/').ifEmpty { page.path }
        return "$path#${url.substringAfter('#', "")}"
    }

    fun <T> attempt(where: String, read: () -> T): T? = try {
        read()
    } catch (e: DocError) {
        errors += "$where: ${e.message}"
        null
    }
}

// The fields an extension adds to its base; one it restates must have the base's type.
internal fun extension(base: List<Property>, extra: List<Property>): List<Property> {
    val inherited = base.associateBy { it.wireName }
    extra.forEach { field ->
        inherited[field.wireName]?.let { if (it.type != field.type) throw DocError("${field.wireName} is ${field.type}, its base's is ${it.type}") }
    }
    return extra.filterNot { it.wireName in inherited }
}
