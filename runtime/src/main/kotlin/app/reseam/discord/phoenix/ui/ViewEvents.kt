// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

import app.reseam.discord.phoenix.WireReader
import app.reseam.discord.phoenix.WireValue
import app.reseam.discord.phoenix.WireWriter

private const val BATCH = 4
private const val HEADER = 16
private val VIEW_EVENT = byteArrayOf(0, 0, 0, 0, 1, 1)

internal class ViewEvent(val node: Int, val event: Int, val value: WireValue) {
    fun encode() = WireWriter().apply { raw(VIEW_EVENT); i32(node); u16(event); value(value) }.bytes()

    companion object {
        // Null for an element that is a host event frame.
        fun parse(element: ByteArray): ViewEvent? {
            if (element.size < VIEW_EVENT.size || !element.copyOf(VIEW_EVENT.size).contentEquals(VIEW_EVENT)) return null
            val reader = WireReader(element).apply { skip(VIEW_EVENT.size) }
            return ViewEvent(reader.i32(), reader.u16(), reader.value())
        }
    }
}

// A batch Java sends Phoenix: a header, then elements, each a host event frame or a view event.
internal class EventBatch(val elements: List<ByteArray>) {
    fun encode(): ByteArray = WireWriter().apply {
        u8(BATCH)
        raw(ByteArray(HEADER - 1))
        elements.forEach { i32(it.size); raw(it) }
    }.bytes()

    companion object {
        fun parse(frame: ByteArray): EventBatch? {
            if (frame.size < HEADER || frame[0].toInt() != BATCH) return null
            val reader = WireReader(frame).apply { skip(HEADER) }
            return EventBatch(buildList { while (reader.hasRemaining) add(reader.bytes(reader.count())) })
        }
    }
}
