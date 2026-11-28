// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.TypeSpec
import java.io.File

/**
 * Kotlin for Discord's objects, gateway events and REST routes: typed views over the JSON Phoenix receives, so
 * handlers read and change fields by name and type, and fields a view doesn't know pass through.
 */
class DiscordApi(definitions: Map<String, Definition>, events: List<GatewayEvent>, private val routes: List<RestRoute>) {
    private val model = ApiModel(definitions, events)
    private val properties = PropertyCode(model)
    private val types = ModelTypes(model, properties)
    private val gateway = GatewayTypes(model, properties)
    private val rest = RestTypes(model, properties)

    fun write(directory: File) {
        model.objects.forEach { file(MODELS, types.objectView(it)).writeTo(directory) }
        model.constants.forEach { file(MODELS, types.constants(it)).writeTo(directory) }
        model.events.forEach { file(GATEWAY, gateway.eventView(it)).writeTo(directory) }
        routes.forEach { file(REST, rest.routeView(it)).writeTo(directory) }
        rest.templates(routes).writeTo(directory)
    }

    private fun file(pkg: String, type: TypeSpec) = FileSpec.builder(pkg, type.name!!).addType(type).build()
}
