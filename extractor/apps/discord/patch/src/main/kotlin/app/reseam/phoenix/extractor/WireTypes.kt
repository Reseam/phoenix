// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.invokeRegisters
import app.reseam.patch.dex.literal
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.regA
import app.reseam.patch.dex.typeRef

private val BOXES = setOf("Ljava/lang/Integer;", "Ljava/lang/Long;", "Ljava/lang/Boolean;", "Ljava/lang/Double;")
private val LISTS = setOf("Ljava/util/ArrayList;")
private val MAPS = setOf("Ljava/util/LinkedHashMap;", "Ljava/util/HashMap;")
private val NULLS = setOf(Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST)
private const val PAIR_INIT = "(Ljava/lang/Object;Ljava/lang/Object;)V"

/**
 * The type of a value a decoder produces, followed from where the value comes from: a reader call,
 * a box around one, a collection the decoder fills, a pair it builds, or a helper that decodes a
 * nested record. A value from anywhere else is reported, never guessed.
 */
internal class WireTypes(
    private val bridge: Bridge,
    private val records: (Method, Int, String) -> List<WireField>,
    private val decoded: (Method, Int, String) -> List<WireField>,
) {
    fun valueType(method: Method, at: Int, register: Int, where: String): WireType {
        val types = method.origins(at, register).mapNotNull { site -> origin(method, site, where) }.distinct()
        return types.singleOrNull() ?: bridge.fail(where, "its value comes from ${types.ifEmpty { listOf("nothing but null") }}")
    }

    // Null for the constant null an optional value starts as.
    private fun origin(method: Method, site: Int, where: String): WireType? {
        val insn = method.instructions[site]
        return when {
            insn.opcode in NULLS && insn.literal == 0L -> null
            insn.opcode == Opcode.CHECK_CAST -> valueType(method, site, insn.regA!!, where)
            insn.opcode == Opcode.NEW_INSTANCE -> built(method, site, insn.typeRef!!, where)
            insn.opcode?.isMoveResult == true -> called(method, site - 1, where)
            else -> bridge.fail(where, "its value comes from ${insn.opcode}")
        }
    }

    private fun called(method: Method, call: Int, where: String): WireType {
        val ref = method.instructions[call].methodRef!!
        val args = method.instructions[call].invokeRegisters!!
        return when {
            ref.definingClass == bridge.reader -> read(method, call, where)
            ref.definingClass in BOXES && ref.name == "valueOf" -> valueType(method, call, args[0], where)
            ref.name == "get" && ref.proto == "(I)Ljava/lang/Object;" -> (valueType(method, call, args[0], where) as? WireType.ListOf)?.item
                ?: bridge.fail(where, "it reads an element of something that is not a list")
            method.instructions[call].opcode == Opcode.INVOKE_STATIC && bridge.reader in parameterTypes(ref.proto) -> helper(ref.definingClass, ref.name, ref.proto, where)
            else -> bridge.fail(where, "its value comes from ${ref.definingClass}->${ref.name}${ref.proto}")
        }
    }

    private fun read(method: Method, call: Int, where: String): WireType = when (method.instructions[call].methodRef!!.proto) {
        "()Ljava/lang/String;" -> WireType.Scalar.STRING
        "()I" -> if (method.instructions[call].methodRef!!.name in bridge.intReaders) WireType.Scalar.INT else bridge.fail(where, "it stores a tag or length")
        "()J" -> WireType.Scalar.LONG
        "()D" -> WireType.Scalar.DOUBLE
        "()Z" -> WireType.Scalar.BOOLEAN
        "($FUNCTION0)Ljava/util/ArrayList;" -> WireType.ListOf(element(method, call, where))
        "($FUNCTION0)Ljava/util/LinkedHashMap;" -> WireType.MapOf(element(method, call, where))
        "($FUNCTION0)Ljava/lang/Object;" -> element(method, call, where)
        // The reader's own decoder of one kind of list, such as headers.
        "()Ljava/util/ArrayList;" -> method.instructions[call].methodRef!!.let { helper(it.definingClass, it.name, it.proto, where) }
        else -> bridge.fail(where, "it reads with ${method.instructions[call].methodRef!!.proto}")
    }

    // What an element decoder returns, typed the same way as a stored value.
    private fun element(method: Method, call: Int, where: String): WireType {
        val decoder = construction(method, call, method.instructions[call].invokeRegisters!![1])
            ?: return bridge.fail(where, "its element decoder is not built in place")
        val body = bridge.lambdaBody(method, decoder, "()Ljava/lang/Object;") ?: return bridge.fail(where, "its element decoder has no body")
        return returned(body.invoke, body.start, where, body.others)
    }

    private fun helper(owner: String, name: String, proto: String, where: String): WireType {
        val method = bridge.bytecode.findClass(owner)?.method(name, proto) ?: return bridge.fail(where, "its helper $owner->$name is missing")
        val decodesRecord = method.instructions.indices.any { bridge.isReaderCall(method, it, "($FUNCTION1)V") }
        return if (decodesRecord) WireType.Record(records(method, 0, where)) else returned(method, 0, where)
    }

    private fun returned(method: Method, start: Int, where: String, others: Set<Int> = emptySet()): WireType {
        val returns = method.reachable(start) { it in others || method.instructions[it].opcode?.isReturn == true }
            .filter { it !in others }
            .filter { method.instructions[it].opcode == Opcode.RETURN_OBJECT }.toList()
        val types = returns.map { valueType(method, it, method.instructions[it].regA!!, where) }.distinct()
        return types.singleOrNull() ?: bridge.fail(where, "it returns ${types.size} kinds of value")
    }

    // A collection or pair the decoder builds: what goes into it decides its type.
    private fun built(method: Method, site: Int, type: String, where: String): WireType {
        val uses = method.instructions.indices.filter { at ->
            method.instructions[at].invokeRegisters?.firstOrNull()?.let { site in method.origins(at, it) } == true
        }
        val calls = uses.map { it to method.instructions[it].methodRef!! }
        return when {
            type in LISTS -> WireType.ListOf(added(method, calls, where))
            type in MAPS -> calls.firstOrNull { it.second.name == "put" }
                ?.let { (at, _) -> WireType.MapOf(valueType(method, at, method.instructions[at].invokeRegisters!![2], where)) }
                ?: bridge.fail(where, "its map is never filled")
            else -> calls.firstOrNull { it.second.name == "<init>" && it.second.proto == PAIR_INIT }?.let { (at, _) ->
                val args = method.instructions[at].invokeRegisters!!
                WireType.PairOf(valueType(method, at, args[1], where), valueType(method, at, args[2], where))
            } ?: record(method, site, where)
        }
    }

    // A record decoded in place is built right after its decoder runs, with no other decode between,
    // so that decoder's keys are its fields. R8 can drop the fields of a record Discord never reads,
    // which leaves the flow from the decode as the only link.
    private fun record(method: Method, site: Int, where: String): WireType {
        val decodes = method.instructions.indices.filter { bridge.isReaderCall(method, it, "($FUNCTION1)V") }.toSet()
        val decode = decodes.filter { from ->
            method.reachable(from) { it != from && (it in decodes || method.instructions[it].opcode?.isReturn == true) }.any { it == site }
        }.singleOrNull() ?: return bridge.fail(where, "it builds ${method.instructions[site].typeRef} after no single decode")
        return WireType.Record(decoded(method, decode, where))
    }

    // A list's elements: what it adds, or what a helper it hands the list to adds.
    private fun added(method: Method, calls: List<Pair<Int, app.reseam.patch.types.MethodRef>>, where: String): WireType {
        calls.firstOrNull { it.second.name == "add" && it.second.proto == "(Ljava/lang/Object;)Z" }?.let { (at, _) ->
            return valueType(method, at, method.instructions[at].invokeRegisters!![1], where)
        }
        val fill = method.instructions.indices.firstOrNull { at ->
            val ref = method.instructions[at].methodRef
            method.instructions[at].opcode == Opcode.INVOKE_STATIC && ref != null && "Ljava/util/ArrayList;" in parameterTypes(ref.proto)
        } ?: return bridge.fail(where, "its list is never filled")
        val ref = method.instructions[fill].methodRef!!
        val helper = bridge.bytecode.findClass(ref.definingClass)?.method(ref.name, ref.proto) ?: return bridge.fail(where, "its list helper is missing")
        val add = helper.instructions.indices.firstOrNull { at -> helper.instructions[at].methodRef?.let { it.name == "add" && it.proto == "(Ljava/lang/Object;)Z" } == true }
            ?: return bridge.fail(where, "its list helper adds nothing")
        return valueType(helper, add, helper.instructions[add].invokeRegisters!![1], where)
    }
}
