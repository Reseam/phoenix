// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

private val ROUTE_PARTS = setOf("Query String Params", "Query String Parameters", "JSON Params", "JSON/Form Params", "Form Params", "Response Body")
private val RETURNS = Regex("""^Returns (?:a|an|the) (?:(?:updated|new|created|private|specific|existing|associated) )?(partial )?(\[[^\]]+]\((?:<[^>]+>|[^)\s]+)\)) object(?: on success| (?:for|of|in|from|representing) [^.,;]+)?\.?$""")
private val RETURNS_LIST = Regex("""^Returns (?:a list|an array) of (partial )?(\[[^\]]+]\((?:<[^>]+>|[^)\s]+)\)) objects(?: on success| (?:for|of|in|from|representing|attached to) [^.,;]+)?\.?$""")
private val CONDITION = Regex(""" (?:if|or|otherwise|unless) """)
private val EMPTY_RESPONSE = Regex("""^Returns an? (?:(?:204|200) empty response|empty object)\b.*""")

/** A documented REST route, with its query parameters, JSON body and response where the docs type them. */
class RestRoute(
    val name: String,
    val method: String,
    val path: String,
    val query: List<Property>,
    val body: List<Property>?,
    /** The response's own fields, from its Response Body table. */
    val response: List<Property>?,
    /** The object, or list of objects, the response is, from the fixed "Returns a [X] object" sentences. */
    val returns: Shape?,
)

// Every documented route, named after its anchor, qualified with its page where pages share a name.
internal fun DocReader.routes(pages: List<Page>): List<RestRoute> {
    val sections = pages.filterNot { it.path.substringAfterLast('/').startsWith("_") }.flatMap { page -> page.sections.filter { it.route != null } }
    val sharedNames = sections.map { baseName(it.anchor) to it.page }.distinct().groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }.keys
    return sections.mapNotNull { section ->
        val base = baseName(section.anchor)
        attempt("$section") { route(if (base in sharedNames) baseName(section.page.path.substringAfterLast('/')) + base else base, section) }
    }
}

private fun DocReader.route(name: String, section: Section): RestRoute {
    val header = section.route!!
    if ('?' in header.url) throw DocError("route url ${header.url} holds a query")
    val parts = section.children.filter { it.level == 6 }.groupBy { it.title.substringBefore(" (") }.filterKeys { it in ROUTE_PARTS }
        .mapValues { (title, found) -> found.singleOrNull() ?: throw DocError("${found.size} \"$title\" sections") }
    val query = (parts["Query String Params"] ?: parts["Query String Parameters"])?.let(::fields).orEmpty()
    val body = (parts["JSON Params"] ?: parts["JSON/Form Params"])?.let(::fields)
    if ("Form Params" in parts) untyped += "route $name: a form body"
    val renamed = RESPONSE_FIELD_ERRATA["${header.method} ${header.url}"].orEmpty()
    val response = parts["Response Body"]?.let(::fields)?.map { it.copy(wireName = renamed[it.wireName] ?: it.wireName) }
    return RestRoute(name, header.method, header.url, query, body, response, if (response == null) returns(name, section) else null)
}

// The object or list a route's response is, when its prose states it in a fixed sentence.
private fun DocReader.returns(name: String, section: Section): Shape? {
    val sentences = section.prose.flatMap { it.trim().split(". ") }.filter { it.startsWith("Returns ") }
    if (sentences.any(EMPTY_RESPONSE::matches)) return null
    val stated = sentences.filterNot(CONDITION::containsMatchIn)
    fun referenced(frame: MatchResult) = reference(frame.groupValues[2], partial = frame.groupValues[1].isNotEmpty(), section.page)
        .takeIf { it is Shape.Ref && it.schema !in enums }
    stated.firstNotNullOfOrNull(RETURNS::matchEntire)?.let(::referenced)?.let { return it }
    stated.firstNotNullOfOrNull(RETURNS_LIST::matchEntire)?.let(::referenced)?.let { return Shape.ListOf(it) }
    untyped += "route $name: " + (sentences.firstOrNull()?.let { "\"${it.take(160)}\"" } ?: "no response documented")
    return null
}
