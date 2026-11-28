// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

sealed interface WireValue {
    data object Null : WireValue

    data class Bool(val value: Boolean) : WireValue

    data class Integer(val value: Long) : WireValue

    data class Float(val value: Double) : WireValue

    // Text and raw bytes share tag 6.
    class Bytes(val value: ByteArray) : WireValue {
        val text get() = String(value, Charsets.UTF_8)

        override fun equals(other: Any?) = other is Bytes && value.contentEquals(other.value)

        override fun hashCode() = value.contentHashCode()

        override fun toString() = text
    }

    data class Array(val items: List<WireValue>) : WireValue

    data class Record(val fields: MutableMap<Int, WireValue> = linkedMapOf()) : WireValue

    data class Dict(val entries: Map<String, WireValue>) : WireValue

    // Resolved from the batch it came in, so it encodes on its own in any batch.
    class Words(val words: IntArray) : WireValue {
        override fun equals(other: Any?) = other is Words && words.contentEquals(other.words)

        override fun hashCode() = words.contentHashCode()

        override fun toString() = "Words(${words.size})"
    }

    // Edges of a layout box, such as a margin or padding.
    data class Rect(val left: kotlin.Float, val top: kotlin.Float, val right: kotlin.Float, val bottom: kotlin.Float) : WireValue
}

fun WireValue.string() = (this as WireValue.Bytes).text

fun WireValue.int() = (this as WireValue.Integer).value.toInt()

fun WireValue.long() = (this as WireValue.Integer).value

fun WireValue.double() = when (this) {
    is WireValue.Float -> value
    else -> (this as WireValue.Integer).value.toDouble()
}

fun WireValue.boolean() = (this as WireValue.Bool).value

// View props carry a number with whatever tag Phoenix gave it; Java reads it as the type it needs.
internal fun WireValue.asLong() = if (this is WireValue.Float) value.toLong() else long()

// A record to change without changing the one it was read from.
internal fun WireValue.copiedRecord(): WireValue.Record = WireValue.Record(record().fields.mapValuesTo(linkedMapOf()) { (_, value) -> value.copied() })

private fun WireValue.copied(): WireValue = when (this) {
    is WireValue.Record -> copiedRecord()
    is WireValue.Array -> WireValue.Array(items.map { it.copied() })
    else -> this
}

fun <T> WireValue.list(item: (WireValue) -> T): List<T> = (this as WireValue.Array).items.map(item)

fun <T> WireValue.map(value: (WireValue) -> T): Map<String, T> = (this as WireValue.Dict).entries.mapValues { value(it.value) }

fun <A, B> WireValue.pair(first: (WireValue) -> A, second: (WireValue) -> B): Pair<A, B> =
    (this as WireValue.Array).items.let { first(it[0]) to second(it[1]) }

internal fun WireValue.record() = this as WireValue.Record

internal fun WireValue.Record.optional(name: String): WireValue? = fields[Phoenix.bridge.id(name)]?.takeUnless { it == WireValue.Null }

internal fun WireValue.Record.required(name: String): WireValue = optional(name) ?: error("the bridge sent no $name")

internal fun WireValue.Record.put(name: String, value: WireValue?) {
    val key = Phoenix.bridge.id(name)
    if (value == null) fields.remove(key) else fields[key] = value
}

fun wire(value: String): WireValue = WireValue.Bytes(value.toByteArray())

fun wire(value: Int): WireValue = WireValue.Integer(value.toLong())

fun wire(value: Long): WireValue = WireValue.Integer(value)

fun wire(value: Double): WireValue = WireValue.Float(value)

fun wire(value: Boolean): WireValue = WireValue.Bool(value)

fun <T> wire(items: List<T>, item: (T) -> WireValue): WireValue = WireValue.Array(items.map(item))

fun <T> wire(entries: Map<String, T>, value: (T) -> WireValue): WireValue = WireValue.Dict(entries.mapValues { value(it.value) })

fun <A, B> wire(pair: Pair<A, B>, first: (A) -> WireValue, second: (B) -> WireValue): WireValue =
    WireValue.Array(listOf(first(pair.first), second(pair.second)))
