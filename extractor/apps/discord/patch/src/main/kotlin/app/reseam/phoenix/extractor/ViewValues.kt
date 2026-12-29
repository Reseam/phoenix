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

internal val FRAMEWORK = listOf("Ljava/", "Landroid/", "Landroidx/", "Lkotlin/")

/**
 * The type of a view prop's value by what Java reads from it: a number by the accessor it calls, a
 * record by the fields it reads by name, a list by how it reads elements, any value by the types it
 * checks for or compares it with, following the value into the helpers it is handed to. Code that
 * handles several props tests the prop's name, so only the way the traced name takes is read.
 */
internal class ViewValues(
    private val bridge: Bridge,
    private val classes: ValueClasses,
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
        if (insn.opcode == Opcode.INSTANCE_OF && method.from(at, insn.regB!!, value)) return listOfNotNull(classes.typeOf(insn.typeRef!!))
        if (insn.opcode == Opcode.CHECK_CAST && method.from(at, insn.regA!!, value)) return listOfNotNull(classes.typeOf(insn.typeRef!!))
        if (insn.opcode == Opcode.IPUT_OBJECT && method.from(at, insn.regA!!, value)) return stored(insn.fieldRef!!, where)
        // A list's backing collection, read directly: its elements are what is taken out of it.
        if (insn.opcode == Opcode.IGET_OBJECT && insn.fieldRef?.definingClass == classes.list && method.from(at, insn.regB!!, value)) {
            return listOf(WireType.ListOf(taken(method, at, Source.Result(at), key, where)))
        }
        val ref = insn.methodRef ?: return emptyList()
        val args = insn.invokeRegisters ?: return emptyList()
        val positions = args.indices.filter { method.from(at, args[it], value) }
        if (positions.isEmpty()) return emptyList()
        val owned = classes.own(ref.definingClass)
        // These types read the value only where they take it as themselves; a record's setter takes any object and stores it.
        if (owned && positions.none { method.takesAsOwner(at, it) }) return emptyList()
        if (ref.name == "put" && positions == listOf(2) && key != null && method.from(at, args[1], key.holder)) return put(method, at, key, where)
        val result = Source.Result(at + 1)
        return when (ref.definingClass) {
            classes.number, in NUMBER_BOXES -> listOfNotNull(number(ref.proto).takeIf { ref.name.endsWith("Value") || ref.definingClass == classes.number })
            classes.record -> listOf(WireType.Record(listOfNotNull(field(method, at, ref.proto, result, key, where))))
            classes.list -> listOfNotNull(element(method, at, ref.proto, result, key, where)?.let(WireType::ListOf))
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

    // A record getter names its field by a constant and returns the field's type.
    private fun field(method: Method, at: Int, proto: String, result: Source, key: Key?, where: String): WireField? {
        val name = parameterTypes(proto).indices.filter { parameterTypes(proto)[it] == STRING }
            .firstNotNullOfOrNull { method.constantString(at, method.argument(at, it)) } ?: return null
        val type = when (val returned = proto.substringAfter(')')) {
            "Z" -> WireType.Scalar.BOOLEAN
            STRING -> WireType.Scalar.STRING
            OBJECT, classes.record, classes.list -> traced(method, at + 1, emptySet(), result, key, "$where.$name").let { if (returned == classes.list && it !is WireType.ListOf) WireType.ListOf(WireType.Dynamic) else it }
            else -> number(proto) ?: return null
        }
        return WireField(name, ids[name] ?: -1, type, false)
    }

    // A list reads an element by index, as the element's type.
    private fun element(method: Method, at: Int, proto: String, result: Source, key: Key?, where: String): WireType? {
        if ("I" !in parameterTypes(proto)) return null
        return when (proto.substringAfter(')')) {
            "Z" -> WireType.Scalar.BOOLEAN
            STRING -> WireType.Scalar.STRING
            classes.record -> traced(method, at + 1, emptySet(), result, key, "$where[]").takeIf { it is WireType.Record } ?: WireType.Record(emptyList())
            else -> number(proto)
        }
    }

    // A value kept in a field is read wherever the field is read.
    private fun stored(field: FieldRef, where: String): List<WireType> {
        val reads = readers(field) ?: return emptyList()
        return once(field.toString()) { reads.flatMap { (method, at) -> uses(method, at + 1, emptySet(), Source.Result(at), null, where) } }
    }

    // A value put in a map under the prop's name is read wherever that name is looked up in the map.
    private fun put(method: Method, at: Int, key: Key, where: String): List<WireType> {
        val map = method.origins(at, method.instructions[at].invokeRegisters!!.first()).singleOrNull()
            ?.let(method.instructions::get)?.takeIf { it.opcode == Opcode.IGET_OBJECT }?.fieldRef ?: return emptyList()
        return kept(map, key.name).flatMap { (reader, get) -> uses(reader, get + 1, emptySet(), Source.Result(get + 1), null, where) }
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
