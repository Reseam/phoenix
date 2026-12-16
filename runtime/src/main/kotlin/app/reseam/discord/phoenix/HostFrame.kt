// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

internal const val CALL = 1
internal const val REPLY = 2
internal const val EVENT = 3

// Phoenix numbers its calls from 1.
internal const val OWN_CALL = 0

private const val HEADER = 16

/**
 * A frame on the host bridge: a call Phoenix makes into a Java module, or an event Java sends it.
 * Header: kind u8, pad u8, module u16, method u16, pad u16, call i32, args length u32.
 */
internal class HostFrame(
    val kind: Int,
    val module: Int,
    val method: Int,
    val call: Int,
    private val args: ByteArray,
    val body: ByteArray,
) {
    constructor(kind: Int, module: Int, method: Int, call: Int, args: WireValue.Record, body: ByteArray) :
        this(kind, module, method, call, WireWriter().apply { value(args) }.bytes(), body)

    fun with(args: WireValue.Record, body: ByteArray) = HostFrame(kind, module, method, call, args, body)

    fun record(): WireValue.Record = if (args.isEmpty()) WireValue.Record() else WireReader(args).value().record()

    // What a module replies when its result follows as an event.
    fun emptyReply() = HostFrame(REPLY, module, method, call, WireValue.Record(), ByteArray(0))

    fun encode(): ByteArray {
        val writer = WireWriter()
        writer.u8(kind)
        writer.u8(0)
        writer.u16(module)
        writer.u16(method)
        writer.u16(0)
        writer.i32(call)
        writer.i32(args.size)
        writer.raw(args)
        writer.raw(body)
        return writer.bytes()
    }

    companion object {
        // The method a call of Phoenix's names, read without parsing the frame.
        fun callMethod(bytes: ByteArray): Int? {
            if (bytes.size < HEADER || bytes[0].toInt() != CALL) return null
            val header = WireReader(bytes).apply { skip(4) }
            val method = header.u16()
            header.skip(2)
            return method.takeIf { header.i32() != OWN_CALL }
        }

        fun parse(bytes: ByteArray): HostFrame? {
            if (bytes.size < HEADER || bytes[0] !in 1..4) return null
            val header = WireReader(bytes)
            val kind = header.u8()
            header.skip(1)
            val module = header.u16()
            val method = header.u16()
            header.skip(2)
            val call = header.i32()
            val length = header.count().takeIf { it <= bytes.size - HEADER } ?: return null
            return HostFrame(kind, module, method, call, bytes.copyOfRange(HEADER, HEADER + length), bytes.copyOfRange(HEADER + length, bytes.size))
        }
    }
}
