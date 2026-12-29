// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

import app.reseam.discord.phoenix.WireReader
import app.reseam.discord.phoenix.WireValue
import app.reseam.discord.phoenix.WireWriter

private const val WIRE_VERSION = 1

private enum class OpCode {
    CREATE, UPDATE, CHILDREN, DELETE, ROOT, FOCUS, SCROLL_TO, REQUEST_FRAME, MOTION, CHILD_EDITS, REVIVE, HANDED_ON;

    companion object {
        fun of(code: Int) = entries.getOrNull(code - 1) ?: error("unknown view op $code")
    }
}

internal class ChildEdit(val keep: Int, val skip: Int, val inserted: List<Int>)

internal sealed interface ViewOp {
    data class Create(val node: Int, val kind: String, val props: Map<Int, WireValue>) : ViewOp

    data class Update(val node: Int, val props: Map<Int, WireValue>) : ViewOp

    data class Children(val parent: Int, val children: List<Int>) : ViewOp

    class ChildEdits(val parent: Int, val edits: List<ChildEdit>) : ViewOp

    data class Delete(val nodes: List<Int>) : ViewOp

    // Brings back the views a delete of [node] named while Java still plays their exit.
    data class Revive(val node: Int) : ViewOp

    // Java shows [node], or drops every view it holds when that is none.
    data class Root(val node: Int) : ViewOp

    class ScrollTo(val node: Int, val request: WireValue) : ViewOp
}

// Ops that change no view are read past.
internal fun viewOps(batch: ByteArray, length: Int): List<ViewOp> = buildList {
    val reader = WireReader(batch, length)
    val version = reader.u8()
    require(version == WIRE_VERSION) { "view wire version $version" }
    with(reader) {
        while (hasRemaining) {
            when (OpCode.of(u8())) {
                OpCode.CREATE -> add(ViewOp.Create(i32(), string(u16()), props()))
                OpCode.UPDATE -> add(ViewOp.Update(i32(), props()))
                OpCode.CHILDREN -> add(ViewOp.Children(i32(), ints()))
                OpCode.DELETE -> add(ViewOp.Delete(ints()))
                OpCode.CHILD_EDITS -> add(ViewOp.ChildEdits(i32(), List(count()) { ChildEdit(i32(), i32(), ints()) }))
                OpCode.REVIVE -> add(ViewOp.Revive(i32()))
                OpCode.ROOT -> add(ViewOp.Root(i32()))
                OpCode.MOTION -> skipInts()
                OpCode.HANDED_ON -> { skip(4); skipInts() }
                OpCode.FOCUS -> if (u8() != 0) skip(4)
                OpCode.SCROLL_TO -> add(ViewOp.ScrollTo(i32(), value()))
                OpCode.REQUEST_FRAME -> Unit
            }
        }
    }
}

internal fun WireWriter.op(op: ViewOp) {
    when (op) {
        is ViewOp.Create -> {
            code(OpCode.CREATE)
            i32(op.node)
            op.kind.toByteArray().let { u16(it.size); raw(it) }
            props(op.props)
        }
        is ViewOp.Update -> { code(OpCode.UPDATE); i32(op.node); props(op.props) }
        is ViewOp.Children -> { code(OpCode.CHILDREN); i32(op.parent); ints(op.children) }
        is ViewOp.ChildEdits -> {
            code(OpCode.CHILD_EDITS)
            i32(op.parent)
            i32(op.edits.size)
            op.edits.forEach { i32(it.keep); i32(it.skip); ints(it.inserted) }
        }
        is ViewOp.Delete -> { code(OpCode.DELETE); ints(op.nodes) }
        is ViewOp.Revive -> { code(OpCode.REVIVE); i32(op.node) }
        is ViewOp.Root -> { code(OpCode.ROOT); i32(op.node) }
        is ViewOp.ScrollTo -> { code(OpCode.SCROLL_TO); i32(op.node); value(op.request) }
    }
}

private fun WireWriter.code(code: OpCode) = u8(code.ordinal + 1)

private fun WireWriter.ints(ints: List<Int>) {
    i32(ints.size)
    ints.forEach(::i32)
}

private fun WireWriter.props(props: Map<Int, WireValue>) {
    u16(props.size)
    props.forEach { (id, value) -> u16(id); value(value) }
}

private fun WireReader.props(): Map<Int, WireValue> = buildMap { repeat(u16()) { put(u16(), value()) } }

private fun WireReader.ints(): List<Int> = List(count()) { i32() }

// What a root op names to drop every view.
internal const val NO_VIEW = 0

internal fun emptyViewBatch() = byteArrayOf(WIRE_VERSION.toByte())
