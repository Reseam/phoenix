// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.fieldRef
import app.reseam.patch.dex.invokeRegisters
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.stringValue
import app.reseam.patch.types.FieldRef

/** Where a traced value comes from: a method's parameter on entry, the result a call returned, or a field read. */
internal sealed interface Source {
    data class Parameter(val register: Int) : Source

    data class Result(val index: Int) : Source

    /** What a read of [field] gives. */
    data class Field(val field: FieldRef) : Source
}

internal fun number(proto: String) = when (proto.substringAfter(')')) {
    "F" -> WireType.Scalar.FLOAT
    "I" -> WireType.Scalar.INT
    "J" -> WireType.Scalar.LONG
    "D" -> WireType.Scalar.DOUBLE
    else -> null
}

// The parameter a call's argument register [word] holds, past wide parameters before it.
internal fun parameterIndex(proto: String, word: Int): Int? {
    if (word < 0) return null
    var at = 0
    parameterTypes(proto).forEachIndexed { index, type ->
        if (at == word) return index
        at += if (type == "J" || type == "D") 2 else 1
    }
    return null
}

// Two readings of one value: records gather their fields, lists their elements, numbers widen, and
// readings of different kinds are each an option the value may be.
internal fun merge(a: WireType, b: WireType): WireType = when {
    a == b -> a
    a == WireType.Dynamic -> b
    b == WireType.Dynamic -> a
    a is WireType.OneOf || b is WireType.OneOf || kind(a) != kind(b) -> oneOf(options(a) + options(b))
    a is WireType.Record && b is WireType.Record -> WireType.Record(
        (a.fields + b.fields).groupBy { it.name }.map { (_, same) -> same.reduce { x, y -> WireField(x.name, x.key, merge(x.type, y.type), false) } }.sortedBy { it.key },
    )
    a is WireType.ListOf && b is WireType.ListOf -> WireType.ListOf(merge(a.item, b.item))
    else -> if (WireType.Scalar.DOUBLE in setOf(a, b) || WireType.Scalar.FLOAT in setOf(a, b)) WireType.Scalar.DOUBLE else WireType.Scalar.LONG
}

private fun options(type: WireType) = (type as? WireType.OneOf)?.options ?: listOf(type)

private fun oneOf(types: List<WireType>): WireType = types.groupBy(::kind).values.map { it.reduce(::merge) }
    .let { it.singleOrNull() ?: WireType.OneOf(it.sortedBy(WireType::toJson)) }

private fun kind(type: WireType): Any = when (type) {
    is WireType.Scalar -> if (type.isNumber) "number" else type
    else -> type::class
}

// The constant string [register] holds at [at], when only one reaches it.
internal fun Method.constantString(at: Int, register: Int) = origins(at, register).singleOrNull()?.let { instructions[it].stringValue }

// Whether a reader call takes, as its index, the int the boxed index in [register] holds.
internal fun Method.isIndex(at: Int, register: Int): Boolean {
    if (!instructions[at].methodRef!!.proto.startsWith("(I)")) return false
    val unboxed = origins(at, argument(at, 0)).singleOrNull() ?: return false
    val unbox = producer(unboxed) ?: return false
    return unbox.methodRef!!.name == "intValue" && from(unboxed - 1, unbox.invokeRegisters!!.first(), Source.Parameter(register))
}

// A library test of the value against a constant, such as an equality check, reads it as the constant's type.
internal fun Method.compared(at: Int, args: List<Int>, positions: List<Int>): WireType? {
    if (instructions[at].methodRef!!.proto.substringAfter(')') != "Z") return null
    return args.indices.filter { it !in positions }.firstNotNullOfOrNull { other ->
        val constant = origins(at, args[other]).singleOrNull()?.let(instructions::get) ?: return@firstNotNullOfOrNull null
        when {
            constant.stringValue != null -> WireType.Scalar.STRING
            constant.opcode == Opcode.SGET_OBJECT && constant.fieldRef?.definingClass == "Ljava/lang/Boolean;" -> WireType.Scalar.BOOLEAN
            else -> null
        }
    }
}
