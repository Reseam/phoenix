// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

/** The host calls Phoenix makes into Java, the events Java sends it, and the view props Java applies, all typed. */
internal class HostSchema(val versionCode: Int, val modules: List<HostModule>, val events: List<HostEvent>, val viewProps: List<ViewProp>)

internal class HostModule(val name: String, val id: Int, val methods: List<HostMethod>)

internal class HostMethod(val name: String, val id: Int, val args: List<WireField>)

/** An event Java sends Phoenix, with its typed fields. */
internal class HostEvent(val name: String, val id: Int, val fields: List<WireField>)

internal class WireField(val name: String, val key: Int, val type: WireType, val required: Boolean)

/** A tagged value's type as the decoder reads it. */
internal sealed interface WireType {
    fun toJson(): String

    enum class Scalar(private val spec: String) : WireType {
        STRING("string"), INT("int"), LONG("long"), FLOAT("float"), DOUBLE("double"), BOOLEAN("boolean");

        val isNumber get() = this != STRING && this != BOOLEAN

        override fun toJson() = quote(spec)
    }

    /** A layout box's left, top, right and bottom edges. */
    data object Rect : WireType {
        override fun toJson() = quote("rect")
    }

    data class ListOf(val item: WireType) : WireType {
        override fun toJson() = "{ \"list\": ${item.toJson()} }"
    }

    data class MapOf(val value: WireType) : WireType {
        override fun toJson() = "{ \"map\": ${value.toJson()} }"
    }

    data class PairOf(val first: WireType, val second: WireType) : WireType {
        override fun toJson() = "{ \"pair\": [${first.toJson()}, ${second.toJson()}] }"
    }

    data class Record(val fields: List<WireField>) : WireType {
        override fun toJson() = "{ \"record\": [${fields.joinToString(", ") { it.toJson() }}] }"
    }

    /** A value Java reads as any of [options], one of each kind. */
    data class OneOf(val options: List<WireType>) : WireType {
        override fun toJson() = "{ \"oneOf\": [${options.joinToString(", ") { it.toJson() }}] }"
    }

    /** A scalar whose kind each value picks, as its tag says, such as a number sent as int or double. */
    data object Dynamic : WireType {
        override fun toJson() = quote("scalar")
    }

    /** Stands in for a value the extractor reported it could not read; a dump with any fails. */
    data object Unread : WireType {
        override fun toJson() = error("unread values are reported, not written")
    }
}

internal fun WireField.toJson() =
    "{ \"name\": ${quote(name)}, \"type\": ${type.toJson()}, \"required\": $required }"

internal fun HostSchema.toJson(): String = buildString {
    append("{\n  \"versionCode\": ").append(versionCode).append(",\n  \"modules\": {")
    modules.forEachIndexed { m, module ->
        append(if (m == 0) "\n" else ",\n").append("    ").append(quote(module.name)).append(": { \"methods\": {")
        module.methods.forEachIndexed { i, method ->
            append(if (i == 0) "\n" else ",\n").append("      ").append(quote(method.name)).append(": ")
            entry("args", method.args, "      ")
        }
        append(if (module.methods.isEmpty()) "} }" else "\n    } }")
    }
    append("\n  },\n  \"events\": {")
    events.forEachIndexed { e, event ->
        append(if (e == 0) "\n" else ",\n").append("    ").append(quote(event.name)).append(": ")
        entry("fields", event.fields, "    ")
    }
    append("\n  },\n  \"viewProps\": {")
    viewProps.forEachIndexed { p, prop -> append(if (p == 0) "\n" else ",\n").append("    ").append(quote(prop.name)).append(": ").append(prop.type.toJson()) }
    append("\n  }\n}\n")
}

// Names only: ids change every build, and the runtime reads them from the app's own name table.
private fun StringBuilder.entry(label: String, fields: List<WireField>, indent: String) {
    append("{ ").append(quote(label)).append(": [")
    fields.forEachIndexed { f, field -> append(if (f == 0) "\n" else ",\n").append(indent).append("  ").append(field.toJson()) }
    append(if (fields.isEmpty()) "] }" else "\n$indent] }")
}

internal fun quote(text: String) = buildString {
    append('"')
    text.forEach { c -> if (c == '"' || c == '\\') append('\\').append(c) else append(c) }
    append('"')
}
