// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.joinToCode
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

private const val UI = "$RUNTIME.ui"
private const val RECORD_PROPERTY = "record"
private const val VALUE_PROPERTY = "value"
private val VIEW = ClassName(UI, "View")
private val VIEW_PROPS = ClassName(UI, "ViewProps")
private val RECORD = WIRE_VALUE.nestedClass("Record")

/**
 * Kotlin for the view props Java applies, from the extracted schema: each prop is a property on a
 * view, read from it and, inside an edit, set on it, typed the way Java reads it. A record prop is
 * a class over a copy of its record, so changing one and setting it back is the edit.
 */
class ViewApi(schema: String) {
    private val props = Json.parseToJsonElement(schema).jsonObject.getValue("viewProps").jsonObject
        .map { (name, type) -> HostField(name, hostType(type, VIEW_PROPS, name, element = false), required = false) }

    fun write(directory: File) {
        val records = TypeSpec.objectBuilder(VIEW_PROPS)
            .addTypes(props.flatMap { it.type.records() }.map(::record))
            .addTypes(props.flatMap { it.type.unions() }.distinctBy { it.kotlin }.map(::union))
            .build()
        FileSpec.builder(UI, VIEW_PROPS.simpleName)
            .addType(records)
            .addProperties(props.map { property(it, VIEW, CodeBlock.of("prop(%S)", it.name)) { value -> CodeBlock.of("set(%S, %L)", it.name, value) } })
            .build()
            .writeTo(directory)
    }

    private fun record(record: HostType.Record): TypeSpec = TypeSpec.classBuilder(record.kotlin)
        .primaryConstructor(FunSpec.constructorBuilder().addParameter(ParameterSpec.builder(RECORD_PROPERTY, RECORD).defaultValue("%T()", RECORD).build()).build())
        .addProperty(PropertySpec.builder(RECORD_PROPERTY, RECORD).initializer(RECORD_PROPERTY).build())
        .addProperties(record.fields.map { field ->
            property(field, null, CodeBlock.of("%N.%M(%S)", RECORD_PROPERTY, ui("field"), field.name)) { value -> CodeBlock.of("%N.%M(%S, %L)", RECORD_PROPERTY, ui("setField"), field.name, value) }
        })
        .addTypes(record.fields.flatMap { it.type.records() }.map(::record))
        .addTypes(record.fields.flatMap { it.type.unions() }.distinctBy { it.kotlin }.map(::union))
        .build()

    // Each option is a class of the sealed type: a record option is the record, any other holds its value.
    private fun union(union: HostType.OneOf): TypeSpec = TypeSpec.interfaceBuilder(union.kotlin).addModifiers(KModifier.SEALED)
        .addTypes(union.options.map { option ->
            if (option is HostType.Record) return@map record(option).toBuilder().addSuperinterface(union.kotlin).build()
            TypeSpec.classBuilder(union.of(option)).addModifiers(KModifier.DATA).addSuperinterface(union.kotlin)
                .primaryConstructor(FunSpec.constructorBuilder().addParameter(VALUE_PROPERTY, option.kotlin).build())
                .addProperty(PropertySpec.builder(VALUE_PROPERTY, option.kotlin).initializer(VALUE_PROPERTY).build())
                .build()
        })
        .build()

    // Null reads a value the view lacks or Discord set to null, and setting null leaves the value as it is.
    private fun property(field: HostField, receiver: ClassName?, get: CodeBlock, set: (CodeBlock) -> CodeBlock): PropertySpec {
        val type = field.type.kotlin.copy(nullable = true)
        return PropertySpec.builder(field.name, type).mutable()
            .apply { receiver?.let(::receiver) }
            .getter(FunSpec.getterBuilder().addStatement("return %L?.takeUnless { it == %T.Null }?.let { v0 -> %L }", get, WIRE_VALUE, read(field.type, CodeBlock.of("v0"), 1)).build())
            .setter(FunSpec.setterBuilder().addParameter("value", type).addStatement("value?.let { v0 -> %L }", set(write(field.type, CodeBlock.of("v0"), 1))).build())
            .build()
    }

    // Numbers arrive with whatever tag Phoenix gave them, and Java converts them to the type it reads.
    private fun read(type: HostType, value: CodeBlock, depth: Int): CodeBlock {
        val next = CodeBlock.of("v$depth")
        return when (type) {
            HostType.Scalar.STRING -> CodeBlock.of("%L.%M()", value, runtime("string"))
            HostType.Scalar.BOOLEAN -> CodeBlock.of("%L.%M()", value, runtime("boolean"))
            HostType.Scalar.INT -> CodeBlock.of("%L.%M().toInt()", value, runtime("asLong"))
            HostType.Scalar.LONG -> CodeBlock.of("%L.%M()", value, runtime("asLong"))
            HostType.Scalar.FLOAT -> CodeBlock.of("%L.%M().toFloat()", value, runtime("double"))
            HostType.Scalar.DOUBLE -> CodeBlock.of("%L.%M()", value, runtime("double"))
            HostType.Dynamic -> value
            HostType.Rect -> CodeBlock.of("(%L as %T)", value, HostType.Rect.kotlin)
            is HostType.ListOf -> CodeBlock.of("%L.%M { %L -> %L }", value, runtime("list"), next, read(type.item, next, depth + 1))
            is HostType.Record -> CodeBlock.of("%T(%L.%M())", type.kotlin, value, runtime("copiedRecord"))
            // The option is the kind of value Phoenix sent.
            is HostType.OneOf -> branches(value, type.options.map { option ->
                val read = read(option, value, depth)
                CodeBlock.of("%L -> %L", wireKinds(option), if (option is HostType.Record) read else CodeBlock.of("%T(%L)", type.of(option), read))
            } + CodeBlock.of("else -> error(%P)", "a ${type.kotlin.simpleName} is no \$$value"))
            is HostType.MapOf, is HostType.PairOf -> error("view props hold no $type")
        }
    }

    private fun write(type: HostType, value: CodeBlock, depth: Int): CodeBlock {
        val next = CodeBlock.of("v$depth")
        return when (type) {
            HostType.Scalar.FLOAT -> CodeBlock.of("%M(%L.toDouble())", runtime("wire"), value)
            is HostType.Scalar -> CodeBlock.of("%M(%L)", runtime("wire"), value)
            HostType.Dynamic, HostType.Rect -> value
            is HostType.ListOf -> CodeBlock.of("%M(%L) { %L -> %L }", runtime("wire"), value, next, write(type.item, next, depth + 1))
            is HostType.Record -> CodeBlock.of("%L.%N", value, RECORD_PROPERTY)
            is HostType.OneOf -> branches(value, type.options.map { option ->
                val held = if (option is HostType.Record) value else CodeBlock.of("%L.%N", value, VALUE_PROPERTY)
                CodeBlock.of("is %T -> %L", type.of(option), write(option, held, depth))
            })
            is HostType.MapOf, is HostType.PairOf -> error("view props hold no $type")
        }
    }

    // A `when` on [value] as one expression, since it sits inside the accessor's statement.
    private fun branches(value: CodeBlock, branches: List<CodeBlock>) =
        CodeBlock.of("when (%L) { %L }", value, branches.joinToCode("; "))

    // The wire values Phoenix sends an option as.
    private fun wireKinds(option: HostType): CodeBlock = when (option) {
        HostType.Scalar.STRING -> CodeBlock.of("is %T", WIRE_VALUE.nestedClass("Bytes"))
        HostType.Scalar.BOOLEAN -> CodeBlock.of("is %T", WIRE_VALUE.nestedClass("Bool"))
        is HostType.Scalar -> CodeBlock.of("is %T, is %T", WIRE_VALUE.nestedClass("Integer"), WIRE_VALUE.nestedClass("Float"))
        is HostType.ListOf -> CodeBlock.of("is %T", WIRE_VALUE.nestedClass("Array"))
        is HostType.Record -> CodeBlock.of("is %T", RECORD)
        HostType.Rect -> CodeBlock.of("is %T", HostType.Rect.kotlin)
        is HostType.MapOf, is HostType.PairOf, is HostType.OneOf, HostType.Dynamic -> error("unions hold no $option")
    }

    private fun runtime(name: String) = MemberName(RUNTIME, name)

    private fun ui(name: String) = MemberName(UI, name)
}
