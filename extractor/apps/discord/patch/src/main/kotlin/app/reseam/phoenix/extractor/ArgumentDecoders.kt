// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.fieldRef
import app.reseam.patch.dex.invokeRegisters
import app.reseam.patch.dex.jumps
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.regA
import app.reseam.patch.dex.regB

/**
 * A host method's arguments: the decoder its case hands the reader, the key branches in that
 * decoder, and whether the method throws when a key is missing.
 */
internal class ArgumentDecoders(private val bridge: Bridge) {
    private val types = WireTypes(bridge, ::arguments, ::decoded)

    fun arguments(method: Method, start: Int, where: String): List<WireField> {
        val decode = method.reachable(start) { method.instructions[it].opcode?.endsFlow == true }
            .firstOrNull { bridge.isReaderCall(method, it, "($FUNCTION1)V") } ?: return emptyList()
        return decoded(method, decode, where)
    }

    /** The fields the record decoder handed to the reader at [decode] reads. */
    fun decoded(method: Method, decode: Int, where: String): List<WireField> {
        val decoder = construction(method, decode, method.instructions[decode].invokeRegisters!![1])
            ?: return emptyList<WireField>().also { bridge.fail(where, "its decoder is not built in place") }
        val body = bridge.lambdaBody(method, decoder, "(Ljava/lang/Object;)Ljava/lang/Object;")
            ?: return emptyList<WireField>().also { bridge.fail(where, "its decoder has no body") }
        val refs = decoder.arguments.filterValues { bridge.isRef(it.type) }
        return body.invoke.keyBranches(body.start, body.others).mapNotNull { (key, target) ->
            val name = bridge.names[key] ?: return@mapNotNull null.also { bridge.fail(where, "key $key has no name") }
            val field = "$where.$name"
            val (holder, type) = body.invoke.storedValue(target, field) ?: return@mapNotNull null.also { bridge.fail(field, "its branch stores nothing") }
            val ref = body.fields.entries.firstOrNull { it.value == holder }?.key?.let(refs::get)
                ?: return@mapNotNull null.also { bridge.fail(field, "its branch stores outside the decoder's fields") }
            WireField(name, key, type, method.isRequired(decode, ref.site))
        }.sortedBy { it.key }
    }

    // Each argument key the decoder compares against, and where its branch starts.
    private fun Method.keyBranches(start: Int, others: Set<Int>): Map<Int, Int> {
        val branches = sortedMapOf<Int, Int>()
        reachable(start) { it in branches.values || it in others || instructions[it].opcode?.endsFlow == true }
            .filter { it !in others }
            .forEach { at ->
            val insn = instructions[at]
            val jumps = jumps(at) ?: return@forEach
            when {
                // A packed switch fills the keys between its cases with jumps to its default.
                insn.isSwitch && isKey(at, insn.regA!!) -> branches += jumps.cases.filterValues { it != jumps.fallsThrough }
                insn.opcode == Opcode.IF_EQ || insn.opcode == Opcode.IF_NE -> keyComparison(at)?.let { key ->
                    branches[key] = if (insn.opcode == Opcode.IF_EQ) jumps.branch!! else jumps.fallsThrough!!
                }
            }
        }
        return branches
    }

    private fun Method.isKey(at: Int, register: Int) = origins(at, register).let { sites ->
        sites.isNotEmpty() && sites.all { producer(it)?.methodRef?.name == "intValue" }
    }

    private fun Method.keyComparison(at: Int): Int? {
        val insn = instructions[at]
        return when {
            isKey(at, insn.regA!!) -> constant(at, insn.regB!!)?.toInt()
            isKey(at, insn.regB!!) -> constant(at, insn.regA!!)?.toInt()
            else -> null
        }
    }

    // The Ref field a key's branch stores into, and the type of what it stores.
    private fun Method.storedValue(start: Int, where: String): Pair<String, WireType>? {
        val store = reachable(start) { instructions[it].opcode?.endsFlow == true }.firstOrNull { at ->
            instructions[at].opcode?.name?.startsWith("IPUT") == true && bridge.isRef(instructions[at].fieldRef?.definingClass)
        } ?: return null
        val holder = origins(store, instructions[store].regB!!).singleOrNull()?.let { instructions[it].fieldRef?.name } ?: return null
        return holder to types.valueType(this, store, instructions[store].regA!!, where)
    }

    // Whether the module throws when the decoder left this Ref empty.
    private fun Method.isRequired(decode: Int, refSite: Int): Boolean =
        reachable(decode) { instructions[it].opcode?.isReturn == true }.any { at ->
            val insn = instructions[at]
            val nullSide = when (insn.opcode) {
                Opcode.IF_NEZ -> jumps(at)?.fallsThrough
                Opcode.IF_EQZ -> jumps(at)?.branch
                else -> null
            } ?: return@any false
            readsRef(at, insn.regA!!, refSite) &&
                reachable(nullSide) { instructions[it].opcode?.endsFlow == true }.take(12).any { instructions[it].opcode == Opcode.THROW }
        }

    private fun Method.readsRef(at: Int, register: Int, refSite: Int): Boolean {
        val site = origins(at, register).singleOrNull() ?: return false
        val insn = instructions[site]
        return when {
            insn.opcode == Opcode.CHECK_CAST -> readsRef(site, insn.regA!!, refSite)
            bridge.isRef(insn.fieldRef?.definingClass) -> refSite in origins(site, insn.regB!!)
            else -> false
        }
    }
}
