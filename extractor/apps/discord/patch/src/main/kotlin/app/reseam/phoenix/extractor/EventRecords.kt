// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.invokeRegisters
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.types.MethodRef

private const val MAP_TAG = 10L
private const val ARRAY_TAG = 7L
private const val CONTEXT = "[I"

/**
 * The records event classes write. A writer opens a record context with `b()`, writes each field as its key then its
 * value, and a nested record opens a context of its own; helpers and a value's own write method can write into a
 * context they are handed.
 */
internal class EventRecords(private val bridge: Bridge, private val writer: String) {
    private val calls = WriterCalls(writer)

    /** Where a record's keys go: a context the method opens, or one it is handed. */
    private sealed interface Context {
        data class Opened(val site: Int) : Context

        data class Handed(val register: Int) : Context
    }

    // What [method] writes: a record when it opens a context, else the one scalar it writes.
    fun written(method: Method, where: String): WireType = method.instructions.indices
        .firstOrNull { calls.isWrite(method, it, "()[I") }
        ?.let { written(method, where, Context.Opened(it + 1)) }
        ?: method.instructions.mapNotNull { it.methodRef?.takeIf { ref -> ref.definingClass == writer }?.let { ref -> scalarWrite(ref.proto) } }
            .distinct().singleOrNull()
        ?: bridge.fail(where, "${method.owner}->${method.name} writes no record or single scalar")

    private fun written(method: Method, where: String, context: Context) = WireType.Record(method.fields(context, where))

    private fun Method.inContext(at: Int, register: Int, context: Context) = when (context) {
        is Context.Opened -> origins(at, register).singleOrNull() == context.site
        is Context.Handed -> entryRegister(at, register) == context.register
    }

    private fun Method.fields(context: Context, where: String): List<WireField> =
        instructions.indices.flatMap { at -> fieldsAt(at, context, where) }.merged()

    private fun Method.fieldsAt(at: Int, context: Context, where: String): List<WireField> {
        val ref = instructions[at].methodRef ?: return emptyList()
        val registers = instructions[at].invokeRegisters!!
        val types = parameterTypes(ref.proto)
        val handedAt = types.indexOf(CONTEXT).takeIf { it >= 0 }?.let { argument(at, it) }
        return when {
            ref.definingClass == writer && ref.proto == "(I[I)V" -> {
                if (!inContext(at, registers[2], context)) return emptyList()
                listOfNotNull(key(at, registers[1], where)?.let { (key, name) -> WireField(name, key, valueWrite(at, "$where.$name"), !calls.isGuarded(this, at)) })
            }
            ref.definingClass != writer && writer in types && handedAt != null && inContext(at, handedAt, context) -> {
                val keyArg = types.withIndex().firstOrNull { it.value == "I" }?.index
                if (keyArg == null) helperFields(ref, where)
                else listOfNotNull(key(at, argument(at, keyArg), where)?.let { (key, name) ->
                    WireField(name, key, keyedHelper(at, "$where.$name"), !calls.isGuarded(this, at))
                })
            }
            else -> emptyList()
        }
    }

    // A helper handed the context with no key of its own writes its fields straight into it.
    private fun helperFields(ref: MethodRef, where: String): List<WireField> {
        val helper = called(ref) ?: return emptyList<WireField>().also { missing(ref, where) }
        return helper.fields(Context.Handed(helper.parameterRegister(parameterTypes(ref.proto).indexOf(CONTEXT))), where)
    }

    // A helper that writes one keyed value: a boxed scalar it is handed, the start of a collection
    // whose elements its caller writes, or whatever it writes after its key.
    private fun Method.keyedHelper(at: Int, where: String): WireType {
        val ref = instructions[at].methodRef!!
        scalarOf(parameterTypes(ref.proto).first())?.let { return it }
        val helper = called(ref) ?: return missing(ref, where)
        val key = helper.instructions.indices.firstOrNull { calls.isWrite(helper, it, "(I[I)V") } ?: return bridge.fail(where, "its helper writes no key")
        return calls.handedTag(helper, key)?.let { collection(constant(at, argument(at, it)), at, where) } ?: helper.valueWrite(key, where)
    }

    private fun Method.key(at: Int, register: Int, where: String): Pair<Int, String>? {
        val key = constant(at, register)?.toInt() ?: return null.also { bridge.fail(where, "a key at $at is not a constant") }
        return key to (bridge.names[key] ?: return null.also { bridge.fail(where, "key $key has no name") })
    }

    // The value after a key: the writer's own next write, or a call handed the writer that writes it.
    private fun Method.valueWrite(key: Int, where: String): WireType {
        val next = calls.next(this, key)
        val ref = instructions[next].methodRef!!
        if (ref.definingClass != writer) return delegated(ref, where)
        val tag = if (ref.proto == "(I)V") constant(next, instructions[next].invokeRegisters!![1]) else null
        return when {
            ref.proto == "()[I" -> written(this, where, Context.Opened(next + 1))
            tag == MAP_TAG || tag == ARRAY_TAG -> collection(tag, next, where)!!
            ref.proto == "(Ljava/util/Collection;Lkotlin/jvm/functions/Function1;)V" -> WireType.ListOf(elementWriter(next, where))
            else -> scalarWrite(ref.proto) ?: bridge.fail(where, "it writes with ${ref.name}${ref.proto}")
        }
    }

    // The collection [tag] starts, whose elements follow [at]; null for a tag of anything else.
    private fun Method.collection(tag: Long?, at: Int, where: String): WireType? = when (tag) {
        MAP_TAG -> WireType.MapOf(elementWrite(at, where))
        ARRAY_TAG -> WireType.ListOf(elementWrite(at, where))
        else -> null
    }

    private fun delegated(ref: MethodRef, where: String) = called(ref)?.let { written(it, where) } ?: missing(ref, where)

    private fun called(ref: MethodRef) = bridge.bytecode.findClass(ref.definingClass)?.method(ref.name, ref.proto)

    private fun missing(ref: MethodRef, where: String) = bridge.fail(where, "${ref.definingClass}->${ref.name} is missing")

    // The elements a collection write hands each element to: what that lambda writes.
    private fun Method.elementWriter(at: Int, where: String): WireType {
        val decoder = construction(this, at, instructions[at].invokeRegisters!![2])
            ?: return bridge.fail(where, "its element writer is not built in place")
        val body = bridge.lambdaBody(this, decoder, "(Ljava/lang/Object;)Ljava/lang/Object;")
            ?: return bridge.fail(where, "its element writer has no body")
        val call = body.invoke.reachable(body.start) { it in body.others || body.invoke.instructions[it].opcode?.isReturn == true }
            .firstOrNull { at ->
                body.invoke.instructions[at].methodRef?.let(calls::reaches) == true
            }
            ?: return bridge.fail(where, "its element writer writes nothing")
        val ref = body.invoke.instructions[call].methodRef!!
        return when {
            ref.definingClass != writer -> delegated(ref, where)
            ref.proto == "()[I" -> written(body.invoke, where, Context.Opened(call + 1))
            else -> scalarWrite(ref.proto) ?: bridge.fail(where, "its elements write with ${ref.proto}")
        }
    }

    // A map's or array's values are what its loop writes past the count: a record when the loop opens
    // a context, one scalar, or a scalar of whichever kind each value is.
    private fun Method.elementWrite(tag: Int, where: String): WireType {
        val loop = (tag + 1 until instructions.size).takeWhile { at -> instructions[at].methodRef?.let { CONTEXT in parameterTypes(it.proto) } != true }
        loop.firstOrNull { calls.isWrite(this, it, "()[I") }?.let { return written(this, where, Context.Opened(it + 1)) }
        val writes = loop.mapNotNull { instructions[it].methodRef?.takeIf { ref -> ref.definingClass == writer && ref.proto != "(I)V" } }
            .mapNotNull { scalarWrite(it.proto) }.distinct()
        val delegate = loop.firstNotNullOfOrNull { at ->
            instructions[at].methodRef?.takeIf { it.name != "<init>" && it.definingClass != writer && writer in parameterTypes(it.proto) }
        }
        return when (writes.size) {
            0 -> delegate?.let { delegated(it, where) } ?: bridge.fail(where, "its elements write nothing")
            1 -> writes.single()
            else -> WireType.Dynamic
        }
    }

    // A writer can write one key on several branches; it is required only when every branch writes it.
    private fun List<WireField>.merged() = groupBy { it.key }.values.map { writes ->
        writes.first().let { WireField(it.name, it.key, it.type, writes.all(WireField::required)) }
    }
}
