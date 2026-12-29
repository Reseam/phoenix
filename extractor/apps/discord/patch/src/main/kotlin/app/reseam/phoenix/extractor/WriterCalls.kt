// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.invokeRegisters
import app.reseam.patch.dex.jumps
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.types.MethodRef

/** The calls that write to [type], the writer an event is handed. */
internal class WriterCalls(private val type: String) {
    fun isWrite(method: Method, at: Int, proto: String) = method.instructions[at].methodRef?.let { it.definingClass == type && it.proto == proto } == true

    /** The first call after [from] on the writer, or handed it. */
    fun next(method: Method, from: Int) = (from + 1 until method.instructions.size).first { at -> method.instructions[at].methodRef?.let(::reaches) == true }

    fun reaches(call: MethodRef) = call.name != "<init>" && (call.definingClass == type || type in parameterTypes(call.proto))

    /** The parameter [helper] writes as the tag of the value whose key it writes at [key]. */
    fun handedTag(helper: Method, key: Int): Int? {
        val next = next(helper, key).takeIf { isWrite(helper, it, "(I)V") } ?: return null
        return helper.entryRegister(next, helper.instructions[next].invokeRegisters!![1])
            ?.let { register -> helper.parameterTypes.indices.firstOrNull { helper.parameterRegister(it) == register } }
    }

    // A field written only when its value is set sits behind a null check that jumps past it.
    fun isGuarded(method: Method, at: Int): Boolean = (0 until at).any { check ->
        method.instructions[check].opcode == Opcode.IF_EQZ && (method.jumps(check)?.branch ?: -1) > at &&
            (check + 1 until at).none { isWrite(method, it, "(I[I)V") }
    }
}

/** The type of what a writer's method with [proto] writes. */
internal fun scalarWrite(proto: String) = when (proto) {
    "(I)V" -> WireType.Scalar.INT
    "(J)V" -> WireType.Scalar.LONG
    "(D)V" -> WireType.Scalar.DOUBLE
    "(Z)V" -> WireType.Scalar.BOOLEAN
    "(Ljava/lang/String;)V" -> WireType.Scalar.STRING
    else -> null
}

internal fun scalarOf(type: String) = when (type) {
    "Ljava/lang/Integer;" -> WireType.Scalar.INT
    "Ljava/lang/Long;" -> WireType.Scalar.LONG
    "Ljava/lang/Double;" -> WireType.Scalar.DOUBLE
    "Ljava/lang/Boolean;" -> WireType.Scalar.BOOLEAN
    "Ljava/lang/String;" -> WireType.Scalar.STRING
    else -> null
}
