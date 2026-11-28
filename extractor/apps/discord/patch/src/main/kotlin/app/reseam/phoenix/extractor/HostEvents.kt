// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.DexClass
import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.invokeRegisters
import app.reseam.patch.dex.jumps
import app.reseam.patch.dex.literal
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.types.MethodRef

private const val GUEST_HOST = "Lcom/discord/nativeapp/bridge/GuestHost;"
private const val MAP_TAG = 10L
private const val ARRAY_TAG = 7L
private const val CONTEXT = "[I"

/**
 * The events Java sends Phoenix, from each event class's writer. A writer opens a record context
 * with `b()`, writes each field as its key then its value, and a nested record opens a context of
 * its own; helpers and a value's own write method can write into a context they are handed.
 */
internal class HostEvents(private val bridge: Bridge) {
    // GuestHost queues an event through a static method taking the event as its second parameter.
    private val eventInterface = bridge.bytecode.findClass(GUEST_HOST)!!.directMethods
        .filter { it.isStatic && it.parameterTypes.firstOrNull() == GUEST_HOST && it.parameterTypes.size > 2 }
        .mapNotNull { bridge.bytecode.findClass(it.parameterTypes[1]) }
        .single(::isEventInterface)

    private val id = eventInterface.methods.single { it.proto == "()I" }
    private val write = eventInterface.methods.single { it.returnType == "V" }
    private val writer = write.parameterTypes.single()

    fun events(): List<HostEvent> = bridge.bytecode.classesImplementing(eventInterface.descriptor).mapNotNull { event ->
        val id = event.method(id.name, id.proto)?.instructions?.firstNotNullOfOrNull { it.literal }?.toInt() ?: return@mapNotNull null
        val name = bridge.names[id] ?: return@mapNotNull null
        val method = event.method(write.name, write.proto) ?: return@mapNotNull null
        val record = written(method, name) as? WireType.Record ?: return@mapNotNull null.also { bridge.fail(name, "it writes no record") }
        HostEvent(name, id, record.fields)
    }.sortedBy { it.id }

    private fun isEventInterface(type: DexClass) = type.isInterface && type.methods.size == 2 &&
        type.methods.any { it.proto == "()I" } && type.methods.any { it.returnType == "V" && it.parameterTypes.size == 1 }

    /** Where a record's keys go: a context the method opens, or one it is handed. */
    private sealed interface Context {
        data class Opened(val site: Int) : Context

        data class Handed(val register: Int) : Context
    }

    // What [method] writes: a record when it opens a context, else the one scalar it writes.
    private fun written(method: Method, where: String): WireType = method.instructions.indices
        .firstOrNull { method.isWrite(it, "()[I") }
        ?.let { WireType.Record(method.fields(Context.Opened(it + 1), where)) }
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
                listOfNotNull(key(at, registers[1], where)?.let { (key, name) -> WireField(name, key, valueWrite(at, "$where.$name"), !isGuarded(at)) })
            }
            ref.definingClass != writer && writer in types && handedAt != null && inContext(at, handedAt, context) -> {
                val keyArg = types.withIndex().firstOrNull { it.value == "I" }?.index
                if (keyArg == null) helperFields(ref, where)
                else listOfNotNull(key(at, argument(at, keyArg), where)?.let { (key, name) ->
                    WireField(name, key, keyedHelper(ref, "$where.$name"), !isGuarded(at))
                })
            }
            else -> emptyList()
        }
    }

    // A helper handed the context with no key of its own writes its fields straight into it.
    private fun helperFields(ref: MethodRef, where: String): List<WireField> {
        val helper = bridge.bytecode.findClass(ref.definingClass)?.method(ref.name, ref.proto)
            ?: return emptyList<WireField>().also { bridge.fail(where, "its helper ${ref.definingClass}->${ref.name} is missing") }
        return helper.fields(Context.Handed(helper.parameterRegister(parameterTypes(ref.proto).indexOf(CONTEXT))), where)
    }

    // A helper that writes one keyed value: a boxed scalar it is handed, or whatever it writes after its key.
    private fun keyedHelper(ref: MethodRef, where: String): WireType {
        scalarOf(parameterTypes(ref.proto).first())?.let { return it }
        val helper = bridge.bytecode.findClass(ref.definingClass)?.method(ref.name, ref.proto)
            ?: return bridge.fail(where, "its helper ${ref.definingClass}->${ref.name} is missing")
        val key = helper.instructions.indices.firstOrNull { helper.isWrite(it, "(I[I)V") } ?: return bridge.fail(where, "its helper writes no key")
        return helper.valueWrite(key, where)
    }

    private fun Method.key(at: Int, register: Int, where: String): Pair<Int, String>? {
        val key = constant(at, register)?.toInt() ?: return null.also { bridge.fail(where, "a key at $at is not a constant") }
        return key to (bridge.names[key] ?: return null.also { bridge.fail(where, "key $key has no name") })
    }

    private fun Method.isWrite(at: Int, proto: String) = instructions[at].methodRef?.let { it.definingClass == writer && it.proto == proto } == true

    // The value after a key: the writer's own next write, or a call handed the writer that writes it.
    private fun Method.valueWrite(key: Int, where: String): WireType {
        val next = (key + 1 until instructions.size).first { at ->
            instructions[at].methodRef?.let { it.name != "<init>" && (it.definingClass == writer || writer in parameterTypes(it.proto)) } == true
        }
        val ref = instructions[next].methodRef!!
        if (ref.definingClass != writer) return delegated(ref, where)
        val tag = if (ref.proto == "(I)V") constant(next, instructions[next].invokeRegisters!![1]) else null
        return when {
            ref.proto == "()[I" -> written(this, where, Context.Opened(next + 1))
            tag == MAP_TAG -> WireType.MapOf(elementWrite(next, where))
            tag == ARRAY_TAG -> WireType.ListOf(elementWrite(next, where))
            ref.proto == "(Ljava/util/Collection;Lkotlin/jvm/functions/Function1;)V" -> WireType.ListOf(elementWriter(next, where))
            else -> scalarWrite(ref.proto) ?: bridge.fail(where, "it writes with ${ref.name}${ref.proto}")
        }
    }

    private fun delegated(ref: MethodRef, where: String): WireType {
        val method = bridge.bytecode.findClass(ref.definingClass)?.method(ref.name, ref.proto)
            ?: return bridge.fail(where, "its writer ${ref.definingClass}->${ref.name} is missing")
        return written(method, where)
    }

    // The elements a collection write hands each element to: what that lambda writes.
    private fun Method.elementWriter(at: Int, where: String): WireType {
        val decoder = construction(this, at, instructions[at].invokeRegisters!![2])
            ?: return bridge.fail(where, "its element writer is not built in place")
        val body = bridge.lambdaBody(this, decoder, "(Ljava/lang/Object;)Ljava/lang/Object;")
            ?: return bridge.fail(where, "its element writer has no body")
        val call = body.invoke.reachable(body.start) { it in body.others || body.invoke.instructions[it].opcode?.isReturn == true }
            .firstOrNull { at ->
                body.invoke.instructions[at].methodRef?.let { it.name != "<init>" && (writer in parameterTypes(it.proto) || it.definingClass == writer) } == true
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
        val loop = (tag + 1 until instructions.size).takeWhile { at -> instructions[at].methodRef?.proto.let { it != "(I[I)V" && it != "([I)V" } }
        loop.firstOrNull { isWrite(it, "()[I") }?.let { return written(this, where, Context.Opened(it + 1)) }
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

    private fun scalarWrite(proto: String) = when (proto) {
        "(I)V" -> WireType.Scalar.INT
        "(J)V" -> WireType.Scalar.LONG
        "(D)V" -> WireType.Scalar.DOUBLE
        "(Z)V" -> WireType.Scalar.BOOLEAN
        "(Ljava/lang/String;)V" -> WireType.Scalar.STRING
        else -> null
    }

    private fun scalarOf(type: String) = when (type) {
        "Ljava/lang/Integer;" -> WireType.Scalar.INT
        "Ljava/lang/Long;" -> WireType.Scalar.LONG
        "Ljava/lang/Double;" -> WireType.Scalar.DOUBLE
        "Ljava/lang/Boolean;" -> WireType.Scalar.BOOLEAN
        "Ljava/lang/String;" -> WireType.Scalar.STRING
        else -> null
    }

    // A writer can write one key on several branches; it is required only when every branch writes it.
    private fun List<WireField>.merged() = groupBy { it.key }.values.map { writes ->
        writes.first().let { WireField(it.name, it.key, it.type, writes.all(WireField::required)) }
    }

    // A field written only when its value is set sits behind a null check that jumps past it.
    private fun Method.isGuarded(at: Int): Boolean = (0 until at).any { check ->
        instructions[check].opcode == Opcode.IF_EQZ && (jumps(check)?.branch ?: -1) > at &&
            (check + 1 until at).none { isWrite(it, "(I[I)V") }
    }
}
