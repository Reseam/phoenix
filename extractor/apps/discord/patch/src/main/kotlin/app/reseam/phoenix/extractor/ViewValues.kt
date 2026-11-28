// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.fieldRef
import app.reseam.patch.dex.invokeRegisters
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.regA
import app.reseam.patch.dex.regB
import app.reseam.patch.dex.typeRef
import app.reseam.patch.types.FieldRef

internal const val STRING = "Ljava/lang/String;"
internal const val OBJECT = "Ljava/lang/Object;"
private val BOXES = setOf("Ljava/lang/Number;", "Ljava/lang/Integer;", "Ljava/lang/Long;", "Ljava/lang/Double;", "Ljava/lang/Float;")
internal val FRAMEWORK = listOf("Ljava/", "Landroid/", "Landroidx/", "Lkotlin/")

/**
 * The type of a view prop's value by what Java reads from it: a number by the accessor it calls, a
 * record by the fields it reads by name, a list by how it reads elements, any value by the types it
 * checks for or compares it with, following the value into the helpers it is handed to. Code that
 * handles several props tests the prop's name, so only the way the traced name takes is read.
 */
internal class ViewValues(
    private val bridge: Bridge,
    private val numberType: String,
    private val recordType: String,
    private val listType: String,
    private val ids: Map<String, Int>,
) {
    private val bytecode = bridge.bytecode

    // A helper call that is being traced, so recursion through it reads nothing more.
    private val tracing = mutableSetOf<String>()

    /** The type of the value [register] holds on entry to [method], read from [start] up to [others]. */
    fun of(method: Method, start: Int, others: Set<Int>, register: Int, key: Key, where: String) =
        traced(method, start, others, Source.Parameter(register), key, where)

    /**
     * The type of a value [method] reads itself through [reader], by the index [register] holds on
     * entry: each kind it reads the index as is one the value may be.
     */
    fun indexed(method: Method, start: Int, others: Set<Int>, register: Int, reader: String, key: Key, where: String): WireType =
        method.walk(start, others, key)
            .filter { at -> method.instructions[at].methodRef?.definingClass == reader && method.isIndex(at, register) }
            .map { at ->
                when (method.instructions[at].methodRef!!.proto.substringAfter(')')) {
                    "Ljava/lang/Boolean;" -> WireType.Scalar.BOOLEAN
                    STRING -> WireType.Scalar.STRING
                    else -> traced(method, at + 1, emptySet(), Source.Result(at + 1), key, where)
                }
            }
            .distinct().reduceOrNull(::merge) ?: bridge.fail(where, "its lambda reads nothing at its index")

    // The type of a value by what the code reads from it: a number by the accessor it calls, a record
    // by the fields it reads, a list by how it reads elements, any value by the types it checks for.
    private fun traced(method: Method, start: Int, others: Set<Int>, value: Source, key: Key?, where: String): WireType =
        uses(method, start, others, value, key, where).distinct().reduceOrNull(::merge) ?: WireType.Dynamic

    private fun uses(method: Method, start: Int, others: Set<Int>, value: Source, key: Key?, where: String): List<WireType> =
        method.walk(start, others, key).flatMap { at -> use(method, at, value, key, where) }.toList()

    private fun use(method: Method, at: Int, value: Source, key: Key?, where: String): List<WireType> {
        val insn = method.instructions[at]
        if (insn.opcode == Opcode.INSTANCE_OF && method.from(at, insn.regB!!, value)) return listOfNotNull(checked(insn.typeRef!!))
        if (insn.opcode == Opcode.CHECK_CAST && method.from(at, insn.regA!!, value)) return listOfNotNull(checked(insn.typeRef!!))
        if (insn.opcode == Opcode.IPUT_OBJECT && method.from(at, insn.regA!!, value)) return stored(insn.fieldRef!!, where)
        // A list's backing collection, read directly: its elements are what is taken out of it.
        if (insn.opcode == Opcode.IGET_OBJECT && insn.fieldRef?.definingClass == listType && method.from(at, insn.regB!!, value)) {
            return listOf(WireType.ListOf(taken(method, at, Source.Result(at), key, where)))
        }
        val ref = insn.methodRef ?: return emptyList()
        val args = insn.invokeRegisters ?: return emptyList()
        val positions = args.indices.filter { method.from(at, args[it], value) }
        if (positions.isEmpty()) return emptyList()
        val owned = ref.definingClass in setOf(numberType, recordType, listType) || ref.definingClass in BOXES
        // These types read the value only where they take it as themselves; a record's setter takes any object and stores it.
        if (owned && positions.none { method.takesAsOwner(at, it) }) return emptyList()
        val result = Source.Result(at + 1)
        return when (ref.definingClass) {
            numberType, in BOXES -> listOfNotNull(number(ref.proto).takeIf { ref.name.endsWith("Value") || ref.definingClass == numberType })
            recordType -> listOf(WireType.Record(listOfNotNull(field(method, at, ref.proto, result, key, where))))
            listType -> listOfNotNull(element(method, at, ref.proto, result, key, where)?.let(WireType::ListOf))
            else -> if (FRAMEWORK.any(ref.definingClass::startsWith)) listOfNotNull(method.compared(at, args, positions)) else positions.flatMap { helper(method, at, it, key, where) }
        }
    }

    // The type of what is taken out of a collection: by index, through an iterator, or by a helper
    // that returns one of its elements.
    private fun taken(method: Method, start: Int, collection: Source, key: Key?, where: String): WireType =
        method.reachable(start, { method.next(it, key) }).flatMap { at ->
            val ref = method.instructions[at].methodRef ?: return@flatMap emptySequence()
            val args = method.instructions[at].invokeRegisters ?: return@flatMap emptySequence()
            val positions = args.indices.filter { method.from(at, args[it], collection) }
            val element = { traced(method, at + 1, emptySet(), Source.Result(at + 1), key, where) }
            when {
                0 in positions && ref.name in setOf("get", "next") -> sequenceOf(element())
                0 in positions && ref.name == "iterator" -> sequenceOf(taken(method, at + 1, Source.Result(at + 1), key, where))
                positions.any { bridge.returnsElement(method, at, it) } -> sequenceOf(element())
                else -> emptySequence()
            }
        }.distinct().reduceOrNull(::merge) ?: WireType.Dynamic

    private fun checked(type: String): WireType? = when (type) {
        "Ljava/lang/Boolean;" -> WireType.Scalar.BOOLEAN
        STRING -> WireType.Scalar.STRING
        "Ljava/lang/Integer;" -> WireType.Scalar.INT
        "Ljava/lang/Long;" -> WireType.Scalar.LONG
        "Ljava/lang/Double;", "Ljava/lang/Float;", "Ljava/lang/Number;" -> WireType.Scalar.DOUBLE
        recordType -> WireType.Record(emptyList())
        listType -> WireType.ListOf(WireType.Dynamic)
        else -> null
    }

    // A record getter names its field by a constant and returns the field's type.
    private fun field(method: Method, at: Int, proto: String, result: Source, key: Key?, where: String): WireField? {
        val name = parameterTypes(proto).indices.filter { parameterTypes(proto)[it] == STRING }
            .firstNotNullOfOrNull { method.constantString(at, method.argument(at, it)) } ?: return null
        val type = when (val returned = proto.substringAfter(')')) {
            "Z" -> WireType.Scalar.BOOLEAN
            STRING -> WireType.Scalar.STRING
            OBJECT, recordType, listType -> traced(method, at + 1, emptySet(), result, key, "$where.$name").let { if (returned == listType && it !is WireType.ListOf) WireType.ListOf(WireType.Dynamic) else it }
            else -> number(proto) ?: return null
        }
        return WireField(name, ids[name] ?: -1, type, false)
    }

    // A list reads an element by index, as the element's type.
    private fun element(method: Method, at: Int, proto: String, result: Source, key: Key?, where: String): WireType? {
        if ("I" !in parameterTypes(proto)) return null
        return when (proto.substringAfter(')')) {
            STRING -> WireType.Scalar.STRING
            recordType -> traced(method, at + 1, emptySet(), result, key, "$where[]").takeIf { it is WireType.Record } ?: WireType.Record(emptyList())
            else -> number(proto)
        }
    }

    // A value kept in a field is read wherever the field is read.
    private fun stored(field: FieldRef, where: String): List<WireType> {
        val reads = readers(field) ?: return emptyList()
        return once(field.toString()) { reads.flatMap { (method, at) -> uses(method, at + 1, emptySet(), Source.Result(at), null, where) } }
    }

    // What a helper reads from the value it is handed as the call's register [position].
    private fun helper(method: Method, at: Int, position: Int, key: Key?, where: String): List<WireType> {
        val callee = bridge.callee(method, at, position, key) ?: return emptyList()
        return once("${callee.method.descriptor}@${callee.start}:${callee.value}") {
            uses(callee.method, callee.start, callee.others, callee.value, callee.key, where)
        }
    }

    // Traces [trace] unless the same trace is already running, as a recursion through it would.
    private fun once(trace: String, read: () -> List<WireType>): List<WireType> {
        if (!tracing.add(trace)) return emptyList()
        return try {
            read()
        } finally {
            tracing.remove(trace)
        }
    }
}
