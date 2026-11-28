// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.BOOLEAN
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.DOUBLE
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.LONG
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.MUTABLE_LIST
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeName

/**
 * A view's property: a typed getter over its JSON field, and a setter writing the value back. Null
 * removes an optional field and writes JSON null to any other.
 */
class PropertyCode(private val model: ApiModel) {
    fun property(property: Property): PropertySpec {
        val type = shapeType(property.type.shape).copy(nullable = property.nullable || property.type.shape == Shape.Of(Scalar.ANY))
        val value = if (type.isNullable) CodeBlock.of("value?.let { v0 -> %L }", json(property.type.shape, "v0", 1)) else json(property.type.shape, "value", 0)
        return PropertySpec.builder(camel(property.wireName), type).mutable()
            .getter(FunSpec.getterBuilder().addStatement("return %L", read(property)).build())
            .setter(
                FunSpec.setterBuilder().addParameter("value", type)
                    .addStatement("json.%M(%S, %L, optional = %L)", helper("write"), property.wireName, value, property.optional).build(),
            )
            .build()
    }

    // The JSON for the Kotlin value [name] of [shape]; nested lambdas name their parameter by depth.
    private fun json(shape: Shape, name: String, depth: Int): CodeBlock {
        val next = "v$depth"
        return when (shape) {
            is Shape.Of -> CodeBlock.of("%L", name)
            is Shape.Ref -> if (model.isConstants(shape)) CodeBlock.of("%L.value", name) else CodeBlock.of("%L.json", name)
            is Shape.Union -> CodeBlock.of("%L.json", name)
            is Shape.ListOf -> CodeBlock.of("%M(%L) { %L -> %L }", helper("jsonArray"), name, next, json(shape.item, next, depth + 1))
            is Shape.MapOf -> CodeBlock.of("%M(%L) { %L -> %L }", helper("jsonObject"), name, next, json(shape.value, next, depth + 1))
        }
    }

    private fun shapeType(shape: Shape): TypeName = when (shape) {
        is Shape.Of -> scalarType(shape.scalar)
        is Shape.Ref -> model.modelClass(shape.schema)
        is Shape.ListOf -> MUTABLE_LIST.parameterizedBy(shapeType(shape.item))
        is Shape.MapOf -> MAP.parameterizedBy(STRING, shapeType(shape.value))
        is Shape.Union -> DISCORD_OBJECT
    }

    private fun scalarType(scalar: Scalar) = when (scalar) {
        Scalar.STRING -> STRING
        Scalar.LONG -> LONG
        Scalar.DOUBLE -> DOUBLE
        Scalar.BOOLEAN -> BOOLEAN
        Scalar.ANY -> ANY
    }

    private fun read(property: Property): CodeBlock {
        val wire = property.wireName
        val nullable = property.nullable
        return when (val shape = property.type.shape) {
            is Shape.Of -> scalarRead(shape.scalar, wire, nullable)
            is Shape.ListOf -> CodeBlock.of("json.%M(%S) { %L }", helper(if (nullable) "listOrNull" else "list"), wire, element(shape.item))
            is Shape.MapOf -> CodeBlock.of("json.%M(%S) { %L }", helper(if (nullable) "mapOrNull" else "map"), wire, element(shape.value))
            else -> if (nullable) CodeBlock.of("json.%M(%S) { %L }", helper("valueOrNull"), wire, element(shape)) else objectRead(shape, wire)
        }
    }

    private fun scalarRead(scalar: Scalar, wire: String, nullable: Boolean): CodeBlock {
        if (scalar == Scalar.ANY) return CodeBlock.of("json.opt(%S)?.takeUnless { it == %T.NULL }", wire, JSON_OBJECT)
        val name = scalar.name.lowercase().replaceFirstChar(Char::uppercase)
        return if (nullable) CodeBlock.of("json.%M(%S)", helper("${scalar.name.lowercase()}OrNull"), wire)
        else CodeBlock.of("json.get%L(%S)", name, wire)
    }

    private fun objectRead(shape: Shape, wire: String): CodeBlock = when (shape) {
        is Shape.Ref -> when (val definition = model.definition(shape.schema)) {
            is Definition.Constants ->
                CodeBlock.of("%T(json.get%L(%S))", model.modelClass(definition.name), constantsType(definition.scalar), wire)
            else -> CodeBlock.of("%T(json.getJSONObject(%S))", model.modelClass(shape.schema), wire)
        }
        is Shape.Union -> CodeBlock.of("%T(json.getJSONObject(%S))", RAW_OBJECT, wire)
        else -> error("$shape is not an object")
    }

    // Converts `it`, a value read from JSON, to the shape's Kotlin type.
    private fun element(shape: Shape): CodeBlock = when (shape) {
        is Shape.Of -> CodeBlock.of(
            when (shape.scalar) {
                Scalar.STRING -> "it as String"
                Scalar.LONG -> "(it as Number).toLong()"
                Scalar.DOUBLE -> "(it as Number).toDouble()"
                Scalar.BOOLEAN -> "it as Boolean"
                Scalar.ANY -> "it"
            },
        )
        is Shape.Ref -> when (val definition = model.definition(shape.schema)) {
            is Definition.Constants -> CodeBlock.of("%T(%L)", model.modelClass(definition.name), element(Shape.Of(definition.scalar)))
            else -> CodeBlock.of("%T(it as %T)", model.modelClass(shape.schema), JSON_OBJECT)
        }
        is Shape.ListOf -> CodeBlock.of("%M(it as %T) { %L }", helper("jsonList"), JSON_ARRAY, element(shape.item))
        is Shape.MapOf -> CodeBlock.of("%M(it as %T) { %L }", helper("jsonMap"), JSON_OBJECT, element(shape.value))
        is Shape.Union -> CodeBlock.of("%T(it as %T)", RAW_OBJECT, JSON_OBJECT)
    }

    private fun constantsType(scalar: Scalar) = if (scalar == Scalar.STRING) "String" else "Long"

    private fun helper(name: String) = MemberName(JSON, name)
}
