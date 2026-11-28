// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import com.squareup.kotlinpoet.ClassName

internal const val MODELS = "app.reseam.discord.phoenix.discord"
internal const val GATEWAY = "app.reseam.discord.phoenix.gateway"
internal const val JSON = "app.reseam.discord.phoenix.json"

internal val JSON_OBJECT = ClassName("org.json", "JSONObject")
internal val JSON_ARRAY = ClassName("org.json", "JSONArray")
internal val DISCORD_OBJECT = ClassName(JSON, "DiscordObject")
internal val RAW_OBJECT = ClassName(JSON, "RawObject")

/** What gets generated: the documented objects and enums the gateway events reach, and the events. */
class ApiModel(private val definitions: Map<String, Definition>, val events: List<GatewayEvent>) {
    val objects = definitions.values.filterIsInstance<Definition.Object>()

    val constants = definitions.values.filterIsInstance<Definition.Constants>()

    fun definition(name: String): Definition = definitions.getValue(name)

    fun modelClass(name: String) = ClassName(MODELS, name)

    fun isConstants(shape: Shape) = shape is Shape.Ref && definitions[shape.schema] is Definition.Constants
}

internal fun camel(wire: String) = wire.split('_').filter(String::isNotEmpty)
    .mapIndexed { i, part -> if (i == 0) part else part.replaceFirstChar(Char::uppercase) }.joinToString("")

internal fun pascal(wire: String) = camel(wire).replaceFirstChar(Char::uppercase)
