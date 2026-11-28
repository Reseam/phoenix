// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeName
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal const val RUNTIME = "app.reseam.discord.phoenix"
internal val WIRE_VALUE = ClassName(RUNTIME, "WireValue")
private val PAIR = ClassName("kotlin", "Pair")

/** A host value's type as the extractor read it from Discord's decoders. */
internal sealed interface HostType {
    val kotlin: TypeName

    enum class Scalar : HostType {
        STRING, INT, LONG, FLOAT, DOUBLE, BOOLEAN;

        override val kotlin get() = ClassName("kotlin", name.lowercase().replaceFirstChar(Char::uppercase))
    }

    /** A scalar whose kind each value's tag picks. */
    data object Dynamic : HostType {
        override val kotlin = WIRE_VALUE
    }

    /** A layout box's edges. */
    data object Rect : HostType {
        override val kotlin = WIRE_VALUE.nestedClass("Rect")
    }

    data class ListOf(val item: HostType) : HostType {
        override val kotlin = LIST.parameterizedBy(item.kotlin)
    }

    data class MapOf(val value: HostType) : HostType {
        override val kotlin = MAP.parameterizedBy(STRING, value.kotlin)
    }

    data class PairOf(val first: HostType, val second: HostType) : HostType {
        override val kotlin = PAIR.parameterizedBy(first.kotlin, second.kotlin)
    }

    data class Record(override val kotlin: ClassName, val fields: List<HostField>) : HostType

    /** A value of one of [options], each of another kind: a sealed type with a class per option. */
    data class OneOf(override val kotlin: ClassName, val options: List<HostType>) : HostType {
        /** An option's class: a record is its own, any other value is held in one named after its kind. */
        fun of(option: HostType): ClassName = (option as? Record)?.kotlin ?: kotlin.nestedClass(option.kind)
    }
}

private val HostType.kind: String get() = when (this) {
    is HostType.Scalar -> name.lowercase().replaceFirstChar(Char::uppercase)
    is HostType.ListOf -> "List"
    is HostType.Record -> "Record"
    HostType.Rect -> "Rect"
    is HostType.MapOf, is HostType.PairOf, is HostType.OneOf, HostType.Dynamic -> error("unions hold no $this")
}

internal class HostField(val name: String, val type: HostType, val required: Boolean) {
    val kotlin = type.kotlin.copy(nullable = !required)
}

/** The records a type holds directly, which become classes nested in the type's owner. */
internal fun HostType.records(): List<HostType.Record> = when (this) {
    is HostType.Record -> listOf(this)
    is HostType.ListOf -> item.records()
    is HostType.MapOf -> value.records()
    is HostType.PairOf -> first.records() + second.records()
    else -> emptyList()
}

/** The unions a type holds directly, which become sealed types nested in the type's owner, with their record options. */
internal fun HostType.unions(): List<HostType.OneOf> = when (this) {
    is HostType.OneOf -> listOf(this)
    is HostType.ListOf -> item.unions()
    is HostType.MapOf -> value.unions()
    is HostType.PairOf -> first.unions() + second.unions()
    else -> emptyList()
}

internal fun hostFields(entry: JsonElement, label: String, owner: ClassName) =
    entry.jsonObject.getValue(label).jsonArray.map { hostField(it.jsonObject, owner) }

private fun hostField(json: JsonObject, owner: ClassName): HostField {
    val name = json.getValue("name").jsonPrimitive.content
    return HostField(name, hostType(json.getValue("type"), owner, name, element = false), json.getValue("required").jsonPrimitive.boolean)
}

// A record nests in its owner, named after its field, singular when it is a collection's element.
internal fun hostType(json: JsonElement, owner: ClassName, field: String, element: Boolean): HostType {
    if (json is JsonPrimitive) return when (json.content) {
        "scalar" -> HostType.Dynamic
        "rect" -> HostType.Rect
        else -> HostType.Scalar.valueOf(json.content.uppercase())
    }
    val (kind, inner) = json.jsonObject.entries.single()
    return when (kind) {
        "list" -> HostType.ListOf(hostType(inner, owner, field, element = true))
        "map" -> HostType.MapOf(hostType(inner, owner, field, element = true))
        "pair" -> inner.jsonArray.map { hostType(it, owner, field, element = true) }.let { (a, b) -> HostType.PairOf(a, b) }
        "record" -> owner.nestedClass(pascal(if (element) field.removeSuffix("s") else field))
            .let { name -> HostType.Record(name, inner.jsonArray.map { hostField(it.jsonObject, name) }) }
        "oneOf" -> oneOf(inner.jsonArray, owner, field)
        else -> error("unknown host type $kind")
    }
}

// Unions of scalars are shared by every value of that shape and named after their options; one
// holding a record or a list is its field's own, named after it as records are.
private fun oneOf(options: List<JsonElement>, owner: ClassName, field: String): HostType.OneOf {
    val scalars = options.all { it is JsonPrimitive }
    val name = owner.nestedClass(if (scalars) options.joinToString("Or") { pascal(it.jsonPrimitive.content) } else pascal(field))
    return HostType.OneOf(name, options.map { hostType(it, name, "record", element = false) })
}
