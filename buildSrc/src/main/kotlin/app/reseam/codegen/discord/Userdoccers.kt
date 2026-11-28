// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

/**
 * Discord's user API as discord-userdoccers documents it: the dispatch events, and every structure
 * and enum they reach. It reads the docs' tables and the fixed sentence the docs use to name an
 * event's payload, and nothing else; any other form fails the build, naming where it is. An event
 * whose payload the docs give only in other prose gets a view with no fields, listed in [untyped].
 */
class Userdoccers(pages: List<Page>) {
    private val reader = DocReader(pages)
    private val documented = reader.dispatchEvents()

    val routes: List<RestRoute> = reader.routes(pages)

    val definitions: Map<String, Definition> = reader.definitions()

    val events = documented.mapNotNull { event ->
        reader.attempt("event ${event.wireName}") {
            val base = event.extends?.let { (definitions.getValue(it) as Definition.Object).properties }.orEmpty()
            GatewayEvent(event.wireName, event.extends, extension(base, event.fields))
        }
    }.also { reader.checkRead() }

    val untyped: List<String> get() = reader.untyped
}
