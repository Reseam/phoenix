// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeSpec

private val GATEWAY_EVENT = ClassName(GATEWAY, "GatewayEvent")

/** A gateway dispatch event: its payload's fields, on top of an object it extends. */
class GatewayEvent(val wireName: String, val extends: String?, val fields: List<Property>) {
    val className = pascal(wireName.lowercase())
}

/** Each event's view, with its companion naming the event for `Gateway.on`. */
class GatewayTypes(private val model: ApiModel, private val properties: PropertyCode) {
    fun eventView(event: GatewayEvent): TypeSpec {
        val type = ClassName(GATEWAY, event.className)
        val builder = event.extends
            ?.let {
                TypeSpec.classBuilder(type).superclass(model.modelClass(it)).addSuperclassConstructorParameter("json")
                    .primaryConstructor(FunSpec.constructorBuilder().addParameter("json", JSON_OBJECT).build())
            }
            ?: view(type)
        val companion = TypeSpec.companionObjectBuilder()
            .superclass(GATEWAY_EVENT.parameterizedBy(type))
            .addSuperclassConstructorParameter("%S, ::%T", event.wireName, type)
        return builder.addProperties(event.fields.map(properties::property)).addType(companion.build()).build()
    }
}
