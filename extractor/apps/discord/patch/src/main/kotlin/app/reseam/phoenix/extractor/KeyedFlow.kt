// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.invokeRegisters
import app.reseam.patch.dex.jumps
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.regA
import app.reseam.patch.types.MethodRef

/** The prop name being traced, and the value a method holds it in: Java hands a lambda the name it applies. */
internal class Key(val name: String, val holder: Source)

// The instructions run from [start] up to [others] or a return, when the prop's name is [key]'s.
internal fun Method.walk(start: Int, others: Set<Int>, key: Key?) =
    reachable(start, { next(it, key) }) { it in others || instructions[it].opcode?.isReturn == true }
        .filter { it !in others }

// Where the code goes on from [at]: a test of the prop's name, by its hash or by equality with a
// constant, goes only the way the name decides.
internal fun Method.next(at: Int, key: Key?): List<Int> {
    val all = successors(at)
    val insn = instructions[at]
    if (key == null || !(insn.isSwitch || insn.opcode == Opcode.IF_EQZ || insn.opcode == Opcode.IF_NEZ)) return all
    val test = origins(at, insn.regA!!).singleOrNull() ?: return all
    val call = producer(test) ?: return all
    val ref = call.methodRef!!
    val registers = call.invokeRegisters!!
    if (registers.none { from(test - 1, it, key.holder) }) return all
    val jumps = jumps(at)!!
    return when {
        insn.isSwitch && ref.name == "hashCode" -> listOfNotNull(jumps.cases[key.name.hashCode()] ?: jumps.fallsThrough)
        !insn.isSwitch && isEquality(ref) -> {
            val constant = registers.firstNotNullOfOrNull { constantString(test - 1, it) } ?: return all
            listOfNotNull(if ((insn.opcode == Opcode.IF_NEZ) == (constant == key.name)) jumps.branch else jumps.fallsThrough)
        }
        else -> all
    }
}

private fun isEquality(ref: MethodRef) =
    (ref.name == "equals" && ref.proto == "($OBJECT)Z") || (ref.definingClass.startsWith("Lkotlin/") && ref.proto == "($OBJECT$OBJECT)Z")
