// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.BOOLEAN
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.DOUBLE
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.LONG
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MUTABLE_LIST
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT

internal const val REST = "app.reseam.discord.phoenix.rest"

private val REST_REQUEST = ClassName(REST, "RestRequest")
private val ROUTE = ClassName(REST, "Route")
private val NETWORKING_REQUEST = ClassName("app.reseam.discord.phoenix.host", "Networking", "Request")

/**
 * A class per route: its path and query parameters, a view over its JSON body, a typed `respond`
 * where the docs type the response, and its companion naming the route for `Rest.on`.
 */
class RestTypes(private val model: ApiModel, private val properties: PropertyCode) {
    fun routeView(route: RestRoute): TypeSpec {
        val type = ClassName(REST, route.name)
        val builder = TypeSpec.classBuilder(type)
            .superclass(REST_REQUEST)
            .primaryConstructor(FunSpec.constructorBuilder().addParameter("request", NETWORKING_REQUEST).build())
            .addSuperclassConstructorParameter("request")
        segments(route.path).forEachIndexed { index, segment ->
            if (segment.startsWith("{")) {
                builder.addProperty(
                    PropertySpec.builder(camel(segment.removeSurrounding("{", "}").replace('.', '_')), STRING)
                        .getter(FunSpec.getterBuilder().addStatement("return segment(%L)", index).build()).build(),
                )
            }
        }
        route.query.forEach { builder.addProperty(query(it)) }
        route.body?.let { fields ->
            val body = type.nestedClass("Body")
            builder.addType(view(body).addProperties(fields.map(properties::property)).build())
            builder.addProperty(PropertySpec.builder("body", body).getter(FunSpec.getterBuilder().addStatement("return %T(json)", body).build()).build())
        }
        val response = route.response?.let { fields ->
            type.nestedClass("Response").also { builder.addType(view(it).addProperties(fields.map(properties::property)).build()) }
        } ?: (route.returns as? Shape.Ref)?.let { model.modelClass(it.schema) }
        response?.let { builder.addFunction(respond(it)) }
        val list = (route.returns as? Shape.ListOf)?.let { model.modelClass((it.item as Shape.Ref).schema) }
        val (body, read) = when {
            response != null -> response to CodeBlock.of("%T(it as %T)", response, JSON_OBJECT)
            list != null -> MUTABLE_LIST.parameterizedBy(list) to CodeBlock.of("%M(it as %T) { item -> %T(item as %T) }", MemberName(JSON, "jsonList"), JSON_ARRAY, list, JSON_OBJECT)
            else -> ANY to CodeBlock.of("it")
        }
        val companion = TypeSpec.companionObjectBuilder()
            .superclass(ROUTE.parameterizedBy(type, body))
            .addSuperclassConstructorParameter("%S, %S, ::%T, { %L }", route.method, route.path, type, read)
        return builder.addType(companion.build()).build()
    }

    /** Every documented route's `METHOD path`, which requests match against to find their route. */
    fun templates(routes: List<RestRoute>): FileSpec = FileSpec.builder(REST, "RouteTemplates")
        .addProperty(
            PropertySpec.builder("ROUTE_TEMPLATES", LIST.parameterizedBy(STRING), KModifier.INTERNAL)
                .initializer("listOf(\n%L)", routes.joinToString("") { CodeBlock.of("%S,\n", "${it.method} ${it.path}").toString() }).build(),
        )
        .build()

    private fun respond(type: ClassName) = FunSpec.builder("respond")
        .addParameter(ParameterSpec.builder("status", INT).defaultValue("200").build())
        .addParameter("body", LambdaTypeName.get(receiver = type, returnType = UNIT))
        .addStatement("respond(status, %T(%T()).apply(body).json)", type, JSON_OBJECT)
        .build()

    // A query parameter, converted from its text by its documented type.
    private fun query(property: Property): PropertySpec {
        val shape = property.type.shape
        val (type, convert) = when {
            shape is Shape.ListOf -> scalar(shape.item).let { (item, convert) -> LIST.parameterizedBy(item) to CodeBlock.of("queryAll(%S).map { %L }", property.wireName, convert) }
            else -> scalar(shape).let { (kotlin, convert) ->
                val text = if (property.nullable) CodeBlock.of("query(%S)?", property.wireName) else CodeBlock.of("required(%S)", property.wireName)
                kotlin.copy(nullable = property.nullable) to CodeBlock.of("%L.let { %L }", text, convert)
            }
        }
        return PropertySpec.builder(camel(property.wireName), type).getter(FunSpec.getterBuilder().addStatement("return %L", convert).build()).build()
    }

    private fun scalar(shape: Shape): Pair<TypeName, CodeBlock> = when {
        shape is Shape.Of -> when (shape.scalar) {
            Scalar.LONG -> LONG to CodeBlock.of("it.toLong()")
            Scalar.DOUBLE -> DOUBLE to CodeBlock.of("it.toDouble()")
            Scalar.BOOLEAN -> BOOLEAN to CodeBlock.of("it.toBoolean()")
            else -> STRING to CodeBlock.of("it")
        }
        model.isConstants(shape) -> (model.definition((shape as Shape.Ref).schema) as Definition.Constants).let { constants ->
            model.modelClass(constants.name) to CodeBlock.of("%T(%L)", model.modelClass(constants.name), if (constants.scalar == Scalar.STRING) "it" else "it.toLong()")
        }
        else -> STRING to CodeBlock.of("it")
    }

    private fun segments(path: String) = path.split('/').drop(1)
}
