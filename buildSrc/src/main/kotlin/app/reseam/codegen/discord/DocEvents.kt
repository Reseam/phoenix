// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

private const val GATEWAY_PAGE = "gateway/gateway-events"
private val PAYLOAD = Regex("""(?:[Tt]he inner|Inner) payload is (?:an? )?(partial )?(\[[^\]]+]\((?:<[^>]+>|[^)\s]+)\)) object(.*)$""")
private val SAME = Regex("""Same as (\[[^\]]+]\((?:<[^>]+>|[^)\s]+)\))\.""")
private val EXTRA = Regex("""^ with the (\[[^\]]+]\((?:<[^>]+>|[^)\s]+)\)) above\.$""")
private val ADDITIONAL = Regex("""^ with an? (?:additional|extra) .*""")
private const val MODIFIED = " with only the modified fields serialized."
private const val NULL_PAYLOAD = "Inner payload is `null`."

internal fun DocReader.dispatchEvents(): List<GatewayEvent> {
    val page = page(GATEWAY_PAGE)
    val index = page.sections.single { it.level == 2 && it.title == "Dispatch Events" }.table!!
    return index.rows.mapNotNull { row ->
        attempt("$GATEWAY_PAGE dispatch ${row[0]}") {
            val link = LINK.matchEntire(row[0]) ?: throw DocError("not a link")
            val section = target(link, page)
            event(link.groupValues[1].uppercase().replace(' ', '_'), section)
        }
    }
}

// An event's payload: its own structure, an object the fixed sentence names, or both.
private fun DocReader.event(wireName: String, section: Section): GatewayEvent {
    val structure = section.children.firstOrNull { it.title == "${section.title} Structure" || it.title == "${section.title} Structure Extra Fields" }
        ?.let(::fields)
    val sentence = section.prose.map(String::trim).firstOrNull { "nner payload" in it || SAME.containsMatchIn(it) }
    sentence?.let(SAME::find)?.let { return event(wireName, target(LINK.matchEntire(it.groupValues[1])!!, section.page)) }
    if (sentence != null && sentence.endsWith(NULL_PAYLOAD)) return GatewayEvent(wireName, null, emptyList())
    if (sentence == null) {
        if (structure == null) untyped += "event $wireName: no payload documented"
        return GatewayEvent(wireName, null, structure.orEmpty())
    }
    val frame = PAYLOAD.find(sentence)
    val rest = frame?.groupValues?.get(3)?.substringBefore(". ")
    val extra = rest?.let(EXTRA::matchEntire)
    val fields = when {
        rest == null -> null
        rest.startsWith(".") || rest.isEmpty() || rest == MODIFIED -> structure.orEmpty()
        extra != null -> fields(target(LINK.matchEntire(extra.groupValues[1])!!, section.page))
        ADDITIONAL.matches(rest) && structure != null -> structure
        else -> null
    }
    if (frame == null || fields == null) {
        untyped += "event $wireName: \"${sentence.take(160)}\""
        return GatewayEvent(wireName, null, emptyList())
    }
    val extends = when (val shape = reference(frame.groupValues[2], partial = frame.groupValues[1].isNotEmpty(), section.page)) {
        is Shape.Ref -> shape.schema
        else -> throw DocError("$wireName extends $shape")
    }
    return GatewayEvent(wireName, extends, fields)
}
