// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.jumps
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.regA
import app.reseam.patch.dex.regB

/** Phoenix's host modules as the app's bytecode declares them, each method with its typed arguments. */
internal class HostModules(private val bridge: Bridge) {
    private val decoders = ArgumentDecoders(bridge)

    // Merged modules split their dispatch into private methods of the same shape, sometimes in an
    // abstract base the modules extend.
    fun modules(): List<HostModule> = bridge.bytecode.classesImplementing(bridge.moduleInterface.descriptor)
        .flatMap { listOf(it) + bridge.bytecode.classesExtending(it.descriptor) }
        .flatMap { module -> module.methods.filter { it.proto == bridge.dispatch.proto } }
        .flatMap { method -> method.methodCases().mapNotNull { (id, start) -> bridge.names[id]?.let { Case(it, id, method, start) } } }
        .groupBy { it.qualified.substringBefore('.') }
        .map { (module, cases) ->
            val methods = cases.map { HostMethod(it.qualified.substringAfter('.'), it.id, decoders.arguments(it.method, it.start, it.qualified)) }
            HostModule(module, bridge.names.entries.first { it.value == module }.key, methods.sortedBy { it.id })
        }
        .sortedBy { it.id }

    private class Case(val qualified: String, val id: Int, val method: Method, val start: Int)

    // R8 merges modules into one class that first picks which module it is, so only branches on the
    // method id parameter give methods: switches, or if-eq chains in small modules.
    private fun Method.methodCases(): Map<Int, Int> {
        val methodId = registersSize - insSize + 1
        val cases = mutableMapOf<Int, Int>()
        instructions.indices.forEach { at ->
            val insn = instructions[at]
            val jumps = jumps(at) ?: return@forEach
            when {
                insn.isSwitch && isParameter(at, insn.regA!!, methodId) -> cases += jumps.cases
                insn.opcode == Opcode.IF_EQ || insn.opcode == Opcode.IF_NE -> {
                    val id = when {
                        isParameter(at, insn.regA!!, methodId) -> constant(at, insn.regB!!)
                        isParameter(at, insn.regB!!, methodId) -> constant(at, insn.regA!!)
                        else -> null
                    } ?: return@forEach
                    cases[id.toInt()] = if (insn.opcode == Opcode.IF_EQ) jumps.branch!! else jumps.fallsThrough!!
                }
            }
        }
        return cases
    }
}
