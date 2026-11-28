// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal enum class Tag {
    NULL, FALSE, TRUE, I32, I64, F64, STRING, ARRAY, RECORD, RECT, MAP, WORDS, WORDS_PATCH;

    companion object {
        fun of(tag: Int) = entries.getOrNull(tag) ?: error("unknown tag $tag")
    }
}

// Discord reuses the buffer across batches, so bytes past `length` are stale.
internal class WireReader(bytes: ByteArray, length: Int = bytes.size) {
    private val buffer = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN)

    // A batch's word lists in the order Java decodes them; a patch copies one by index.
    private val lists = mutableListOf<IntArray>()

    val hasRemaining get() = buffer.hasRemaining()

    fun u8() = buffer.get().toInt() and 0xff

    fun u16() = buffer.short.toInt() and 0xffff

    fun i32() = buffer.int

    fun i64() = buffer.long

    fun f32() = buffer.float

    // Every counted item takes at least one byte, so a count past what is left is a misread.
    fun count() = buffer.int.also { require(it in 0..buffer.remaining()) { "count $it out of range" } }

    fun skip(bytes: Int) {
        buffer.position(buffer.position() + bytes)
    }

    fun skipInts() = skip(Int.SIZE_BYTES * count())

    fun string(length: Int) = String(bytes(length), Charsets.UTF_8)

    fun bytes(length: Int): ByteArray = ByteArray(length).also(buffer::get)

    fun words(): IntArray = count().also { require(it <= buffer.remaining() / Int.SIZE_BYTES) { "word count $it out of range" } }
        .let { size -> IntArray(size) { i32() } }.also(lists::add)

    fun wordsPatch(): IntArray {
        val words = lists[i32()].copyOf()
        repeat(u16()) { words[u16()] = i32() }
        return words.also(lists::add)
    }

    fun value(): WireValue = when (Tag.of(u8())) {
        Tag.NULL -> WireValue.Null
        Tag.FALSE -> WireValue.Bool(false)
        Tag.TRUE -> WireValue.Bool(true)
        Tag.I32 -> WireValue.Integer(i32().toLong())
        Tag.I64 -> WireValue.Integer(i64())
        Tag.F64 -> WireValue.Float(Double.fromBits(i64()))
        Tag.STRING -> WireValue.Bytes(bytes(count()))
        Tag.ARRAY -> WireValue.Array(List(count()) { value() })
        Tag.RECORD -> WireValue.Record(List(count()) { u16() to value() }.toMap(linkedMapOf()))
        Tag.MAP -> WireValue.Dict(List(count()) { string(count()) to value() }.toMap())
        Tag.RECT -> WireValue.Rect(f32(), f32(), f32(), f32())
        Tag.WORDS -> WireValue.Words(words())
        Tag.WORDS_PATCH -> WireValue.Words(wordsPatch())
    }

    private fun skipValue() = skip(Tag.of(u8()))

    private fun skip(tag: Tag) {
        when (tag) {
            Tag.NULL, Tag.FALSE, Tag.TRUE -> Unit
            Tag.I32 -> skip(4)
            Tag.I64, Tag.F64 -> skip(8)
            Tag.STRING -> skip(count())
            Tag.ARRAY -> repeat(count()) { skipValue() }
            Tag.RECORD -> repeat(count()) { skip(2); skipValue() }
            Tag.RECT -> skip(16)
            Tag.MAP -> repeat(count()) { skip(count()); skipValue() }
            Tag.WORDS -> words()
            Tag.WORDS_PATCH -> wordsPatch()
        }
    }
}

internal class WireWriter {
    private val out = ByteArrayOutputStream()

    fun bytes(): ByteArray = out.toByteArray()

    fun u8(value: Int) = out.write(value)

    fun u16(value: Int) = put(2) { putShort(value.toShort()) }

    fun i32(value: Int) = put(4) { putInt(value) }

    fun raw(bytes: ByteArray) = out.write(bytes)

    fun value(value: WireValue) {
        when (value) {
            WireValue.Null -> u8(Tag.NULL.ordinal)
            is WireValue.Bool -> u8(if (value.value) Tag.TRUE.ordinal else Tag.FALSE.ordinal)
            is WireValue.Integer ->
                if (value.value in Int.MIN_VALUE..Int.MAX_VALUE) { u8(Tag.I32.ordinal); i32(value.value.toInt()) }
                else { u8(Tag.I64.ordinal); put(8) { putLong(value.value) } }
            is WireValue.Float -> { u8(Tag.F64.ordinal); put(8) { putDouble(value.value) } }
            is WireValue.Bytes -> { u8(Tag.STRING.ordinal); i32(value.value.size); raw(value.value) }
            is WireValue.Array -> { u8(Tag.ARRAY.ordinal); i32(value.items.size); value.items.forEach(::value) }
            is WireValue.Record -> {
                u8(Tag.RECORD.ordinal)
                i32(value.fields.size)
                value.fields.forEach { (key, field) -> u16(key); value(field) }
            }
            is WireValue.Dict -> {
                u8(Tag.MAP.ordinal)
                i32(value.entries.size)
                value.entries.forEach { (key, entry) -> key.toByteArray().let { i32(it.size); raw(it) }; value(entry) }
            }
            is WireValue.Words -> { u8(Tag.WORDS.ordinal); i32(value.words.size); value.words.forEach(::i32) }
            is WireValue.Rect -> { u8(Tag.RECT.ordinal); put(16) { putFloat(value.left); putFloat(value.top); putFloat(value.right); putFloat(value.bottom) } }
        }
    }

    private fun put(size: Int, write: ByteBuffer.() -> Unit) =
        raw(ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(write).array())
}
