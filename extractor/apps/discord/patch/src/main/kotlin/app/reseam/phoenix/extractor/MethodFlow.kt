// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.fieldRef
import app.reseam.patch.dex.jumps
import app.reseam.patch.dex.literal
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.regA
import app.reseam.patch.dex.regB
import app.reseam.patch.dex.writers
import app.reseam.patch.types.Instruction

private val MOVES = setOf(
    Opcode.MOVE, Opcode.MOVE_FROM16, Opcode.MOVE_16, Opcode.MOVE_OBJECT, Opcode.MOVE_OBJECT_FROM16, Opcode.MOVE_OBJECT_16,
)

private val CONSTANTS = setOf(Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST, Opcode.CONST_HIGH16)

/** The instructions that produced the value in [register] at [index], past any moves. */
internal fun Method.origins(index: Int, register: Int): List<Int> = origins(index, register, mutableSetOf())

// Moves inside loops can feed each other, so each (instruction, register) is followed once.
private fun Method.origins(index: Int, register: Int, seen: MutableSet<Pair<Int, Int>>): List<Int> {
    if (!seen.add(index to register)) return emptyList()
    return writers(index, register)?.indices.orEmpty().flatMap { at ->
        if (instructions[at].opcode in MOVES) origins(at, instructions[at].regB!!, seen) else listOf(at)
    }
}

/** Whether the value in [register] at [index] is only what the method's [parameter] register held on entry. */
internal fun Method.isParameter(index: Int, register: Int, parameter: Int): Boolean = isParameter(index, register, parameter, mutableSetOf())

private fun Method.isParameter(index: Int, register: Int, parameter: Int, seen: MutableSet<Pair<Int, Int>>): Boolean {
    if (!seen.add(index to register)) return true
    val writers = writers(index, register) ?: return false
    if (writers.fromEntry && register != parameter) return false
    return (writers.fromEntry || writers.indices.isNotEmpty()) && writers.indices.all { at ->
        instructions[at].opcode in MOVES && isParameter(at, instructions[at].regB!!, parameter, seen)
    }
}

/** The register the method was entered with that the value in [register] at [index] copies, past any moves. */
internal fun Method.entryRegister(index: Int, register: Int): Int? = entryRegister(index, register, mutableSetOf())

private fun Method.entryRegister(index: Int, register: Int, seen: MutableSet<Pair<Int, Int>>): Int? {
    if (!seen.add(index to register)) return null
    val writers = writers(index, register) ?: return null
    if (writers.indices.isEmpty()) return register.takeIf { writers.fromEntry }
    return writers.indices.map { at -> if (instructions[at].opcode in MOVES) entryRegister(at, instructions[at].regB!!, seen) else null }
        .distinct().singleOrNull()
}

/** The constant [register] holds at [index], when only that constant reaches it. */
internal fun Method.constant(index: Int, register: Int): Long? =
    origins(index, register).map { instructions[it] }.singleOrNull()?.takeIf { it.opcode in CONSTANTS && !mayBeEntry(index, register, mutableSetOf()) }?.literal

// Whether the value in [register] at [index] may be one the method was entered with, past any moves.
private fun Method.mayBeEntry(index: Int, register: Int, seen: MutableSet<Pair<Int, Int>>): Boolean {
    if (!seen.add(index to register)) return false
    val writers = writers(index, register) ?: return false
    return writers.fromEntry || writers.indices.any { instructions[it].opcode in MOVES && mayBeEntry(it, instructions[it].regB!!, seen) }
}

/** The call whose result a `move-result` at [index] takes. */
internal fun Method.producer(index: Int): Instruction? =
    instructions[index].takeIf { it.opcode?.isMoveResult == true }?.let { instructions[index - 1] }?.takeIf { it.methodRef != null }

internal fun Method.successors(index: Int): List<Int> =
    jumps(index)?.let { listOfNotNull(it.fallsThrough, it.branch) + it.cases.values }.orEmpty()

/** Instructions reachable from [start] in visit order through [next], without walking past those [stop] accepts. */
internal fun Method.reachable(start: Int, next: (Int) -> List<Int> = ::successors, stop: (Int) -> Boolean = { false }): Sequence<Int> = sequence {
    val seen = mutableSetOf(start)
    val queue = ArrayDeque(listOf(start))
    while (queue.isNotEmpty()) {
        val index = queue.removeFirst()
        yield(index)
        if (stop(index)) continue
        next(index).filter(seen::add).forEach(queue::addLast)
    }
}

internal val Instruction.isSwitch get() = opcode == Opcode.PACKED_SWITCH || opcode == Opcode.SPARSE_SWITCH

/** Whether the value in [register] at [index] may be [source] on some path, past moves and casts. */
internal fun Method.from(index: Int, register: Int, source: Source): Boolean = from(index, register, source, mutableSetOf())

private fun Method.from(index: Int, register: Int, source: Source, seen: MutableSet<Pair<Int, Int>>): Boolean {
    if (!seen.add(index to register)) return false
    val writers = writers(index, register) ?: return false
    if (writers.fromEntry && source is Source.Parameter && register == source.register) return true
    return writers.indices.any { at ->
        val insn = instructions[at]
        when {
            insn.opcode in MOVES || insn.opcode == Opcode.CHECK_CAST -> from(at, if (insn.opcode == Opcode.CHECK_CAST) insn.regA!! else insn.regB!!, source, seen)
            source is Source.Result -> at == source.index
            source is Source.Field -> insn.opcode == Opcode.IGET_OBJECT && insn.fieldRef == source.field
            else -> false
        }
    }
}
