// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.codegen.discord

import com.squareup.kotlinpoet.BYTE_ARRAY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeSpec
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

private const val HOST = "$RUNTIME.host"
private const val EVENTS = "$HOST.event"
private const val RECORD_PROPERTY = "record"
private const val PAYLOAD = "payload"

private val RECORD = WIRE_VALUE.nestedClass("Record")
private val HOST_CALL = ClassName(HOST, "HostCall")
private val HOST_EVENT = ClassName(HOST, "HostEvent")
private val HOST_METHOD = ClassName(HOST, "HostMethod")
private val HOST_EVENT_TYPE = ClassName(HOST, "HostEventType")

/**
 * Kotlin for Phoenix's host bridge from the extracted schema: per module, a class per method; per
 * event, a class. Each is a typed view over the frame's own record, so handlers change fields in
 * place, fields the schema doesn't know pass through, and keys resolve by name in the running build.
 */
class HostApi(schema: String) {
    private val root = Json.parseToJsonElement(schema).jsonObject

    fun write(directory: File) {
        root.getValue("modules").jsonObject.forEach { (module, value) ->
            val type = TypeSpec.objectBuilder(module)
            value.jsonObject.getValue("methods").jsonObject.forEach { (method, entry) ->
                val name = ClassName(HOST, module, pascal(method))
                val companion = TypeSpec.companionObjectBuilder()
                    .superclass(HOST_METHOD.parameterizedBy(name))
                    .addSuperclassConstructorParameter("%S, ::%T", "$module.$method", name)
                type.addType(message(name, hostFields(entry, "args", name), HOST_CALL).addType(companion.build()).build())
            }
            FileSpec.builder(HOST, module).addType(type.build()).build().writeTo(directory)
        }
        root.getValue("events").jsonObject.forEach { (event, entry) ->
            val name = ClassName(EVENTS, pascal(event.removePrefix("@")))
            val eventName = PropertySpec.builder("eventName", STRING, KModifier.OVERRIDE)
                .getter(FunSpec.getterBuilder().addStatement("return %S", event).build())
            val companion = TypeSpec.companionObjectBuilder()
                .superclass(HOST_EVENT_TYPE.parameterizedBy(name))
                .addSuperclassConstructorParameter("%S, ::%T", event, name)
            val type = message(name, hostFields(entry, "fields", name), HOST_EVENT).addProperty(eventName.build()).addType(companion.build())
            FileSpec.builder(EVENTS, name.simpleName).addType(type.build()).build().writeTo(directory)
        }
    }

    /** Every bridge name the generated API resolves at runtime: methods, events and record keys. */
    fun names(): List<String> {
        val names = sortedSetOf<String>()
        fun walk(fields: List<HostField>) {
            fields.forEach { field ->
                names += field.name
                walk(field.type.records().flatMap { it.fields })
            }
        }
        root.getValue("modules").jsonObject.forEach { (module, value) ->
            value.jsonObject.getValue("methods").jsonObject.forEach { (method, entry) ->
                names += "$module.$method"
                walk(hostFields(entry, "args", ClassName(HOST, module)))
            }
        }
        root.getValue("events").jsonObject.forEach { (event, entry) ->
            names += event
            walk(hostFields(entry, "fields", ClassName(EVENTS, "Event")))
        }
        return names.toList()
    }

    // A call or event: a record view that also carries the bytes after its arguments.
    private fun message(name: ClassName, fields: List<HostField>, supertype: ClassName): TypeSpec.Builder {
        val payload = ParameterSpec.builder(PAYLOAD, BYTE_ARRAY).defaultValue("ByteArray(0)").build()
        return view(name, fields, payload, KModifier.OVERRIDE)
            .addSuperinterface(supertype)
            .addProperty(PropertySpec.builder(PAYLOAD, BYTE_ARRAY, KModifier.OVERRIDE).mutable().initializer(PAYLOAD).build())
    }

    private fun record(record: HostType.Record) = view(record.kotlin, record.fields, null).build()

    // The view over [RECORD_PROPERTY], with a constructor from its fields for building one.
    private fun view(name: ClassName, fields: List<HostField>, payload: ParameterSpec?, vararg modifiers: KModifier): TypeSpec.Builder {
        val primary = FunSpec.constructorBuilder().addParameter(RECORD_PROPERTY, RECORD)
        val build = FunSpec.constructorBuilder()
        fields.forEach { build.addParameter(ParameterSpec.builder(it.name, it.kotlin).apply { if (!it.required) defaultValue("null") }.build()) }
        if (payload == null) {
            build.callThisConstructor(CodeBlock.of("%T()", RECORD))
        } else {
            primary.addParameter(payload)
            build.addParameter(payload).callThisConstructor(CodeBlock.of("%T(), %N", RECORD, PAYLOAD))
        }
        fields.forEach { build.addStatement("this.%N = %N", it.name, it.name) }
        return TypeSpec.classBuilder(name)
            .primaryConstructor(primary.build())
            .addFunction(build.build())
            .addProperty(PropertySpec.builder(RECORD_PROPERTY, RECORD, *modifiers).initializer(RECORD_PROPERTY).build())
            .addProperties(fields.map(::property))
            .addTypes(fields.flatMap { it.type.records() }.map(::record))
    }

    private fun property(field: HostField): PropertySpec {
        val getter = if (field.required) read(field.type, CodeBlock.of("%N.%M(%S)", RECORD_PROPERTY, runtime("required"), field.name), 0)
        else CodeBlock.of("%N.%M(%S)?.let { v0 -> %L }", RECORD_PROPERTY, runtime("optional"), field.name, read(field.type, CodeBlock.of("v0"), 1))
        val value = if (field.required) write(field.type, CodeBlock.of("value"), 0) else CodeBlock.of("value?.let { v0 -> %L }", write(field.type, CodeBlock.of("v0"), 1))
        return PropertySpec.builder(field.name, field.kotlin).mutable()
            .getter(FunSpec.getterBuilder().addStatement("return %L", getter).build())
            .setter(FunSpec.setterBuilder().addParameter("value", field.kotlin).addStatement("%N.%M(%S, %L)", RECORD_PROPERTY, runtime("put"), field.name, value).build())
            .build()
    }

    // Reads [type] out of the WireValue [value]; nested lambdas name their parameter by depth.
    private fun read(type: HostType, value: CodeBlock, depth: Int): CodeBlock {
        val next = CodeBlock.of("v$depth")
        return when (type) {
            is HostType.Scalar -> CodeBlock.of("%L.%M()", value, runtime(type.name.lowercase()))
            HostType.Dynamic -> value
            HostType.Rect -> CodeBlock.of("(%L as %T)", value, HostType.Rect.kotlin)
            is HostType.ListOf -> CodeBlock.of("%L.%M { %L -> %L }", value, runtime("list"), next, read(type.item, next, depth + 1))
            is HostType.MapOf -> CodeBlock.of("%L.%M { %L -> %L }", value, runtime("map"), next, read(type.value, next, depth + 1))
            is HostType.PairOf -> CodeBlock.of(
                "%L.%M({ %L -> %L }, { %L -> %L })", value, runtime("pair"),
                next, read(type.first, next, depth + 1), next, read(type.second, next, depth + 1),
            )
            is HostType.Record -> CodeBlock.of("%T(%L.%M())", type.kotlin, value, runtime("record"))
            is HostType.OneOf -> error("host calls hold no $type")
        }
    }

    private fun write(type: HostType, value: CodeBlock, depth: Int): CodeBlock {
        val next = CodeBlock.of("v$depth")
        return when (type) {
            is HostType.Scalar -> CodeBlock.of("%M(%L)", runtime("wire"), value)
            HostType.Dynamic, HostType.Rect -> value
            is HostType.ListOf -> CodeBlock.of("%M(%L) { %L -> %L }", runtime("wire"), value, next, write(type.item, next, depth + 1))
            is HostType.MapOf -> CodeBlock.of("%M(%L) { %L -> %L }", runtime("wire"), value, next, write(type.value, next, depth + 1))
            is HostType.PairOf -> CodeBlock.of(
                "%M(%L, { %L -> %L }, { %L -> %L })", runtime("wire"), value,
                next, write(type.first, next, depth + 1), next, write(type.second, next, depth + 1),
            )
            is HostType.Record -> CodeBlock.of("%L.%N", value, RECORD_PROPERTY)
            is HostType.OneOf -> error("host calls hold no $type")
        }
    }

    private fun runtime(name: String) = MemberName(RUNTIME, name)
}
