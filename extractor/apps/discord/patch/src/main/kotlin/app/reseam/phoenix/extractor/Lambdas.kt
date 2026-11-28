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
import app.reseam.patch.dex.typeRef

internal class Argument(val register: Int, val type: String, val site: Int)

/** A `new-instance` and its constructor call, with each constructor argument by parameter. */
internal class Construction(val type: String, val proto: String, val init: Int, val arguments: Map<Int, Argument>) {
    val selectorParam get() = arguments.entries.firstOrNull { it.value.type == "I" }?.key
}

/**
 * R8 merges lambdas into one class that switches on a selector; the body this lambda selects, which
 * ends where another selector's body begins.
 */
internal class LambdaBody(val invoke: Method, val start: Int, val fields: Map<Int, String>, val others: Set<Int>)

internal fun Bridge.lambdaBody(method: Method, decoder: Construction, invokeProto: String): LambdaBody? {
    val lambda = bytecode.findClass(decoder.type) ?: return null
    val fields = lambda.method("<init>", decoder.proto)?.parameterFields() ?: return null
    val invoke = lambda.method("invoke", invokeProto) ?: return null
    val selector = decoder.selectorParam?.let { method.constant(decoder.init, decoder.arguments.getValue(it).register) }
    val cases = invoke.selectorCases(fields[decoder.selectorParam])
    val start = selector?.let { cases.targets[it.toInt()] ?: cases.default } ?: 0
    return LambdaBody(invoke, start, fields, (cases.targets.values + listOfNotNull(cases.default)).toSet() - start)
}

private class SelectorCases(val targets: Map<Int, Int>, val default: Int?)

/** Where the object in [register] at [index] is built: in place, or in the static initializer of the field it is read from. */
internal fun Bridge.built(method: Method, index: Int, register: Int): Pair<Method, Construction>? {
    construction(method, index, register)?.let { return method to it }
    val field = method.origins(index, register).singleOrNull()?.let(method.instructions::get)
        ?.takeIf { it.opcode == Opcode.SGET_OBJECT }?.fieldRef ?: return null
    val clinit = bytecode.findClass(field.definingClass)?.method("<clinit>", "()V") ?: return null
    val store = clinit.instructions.indices.lastOrNull { clinit.instructions[it].opcode == Opcode.SPUT_OBJECT && clinit.instructions[it].fieldRef == field } ?: return null
    return construction(clinit, store, clinit.instructions[store].regA!!)?.let { clinit to it }
}

/** Whether [method] holds the bodies of merged lambdas, switching on the selector its class's constructor stores. */
internal fun Bridge.isMerged(method: Method): Boolean {
    val type = bytecode.findClass(method.owner) ?: return false
    val selectors = type.directMethods.filter { it.name == "<init>" }
        .flatMap { init -> init.parameterFields().filterKeys { init.parameterTypes[it] == "I" }.values }
    return selectors.any { field ->
        method.instructions.indices.any { at ->
            method.instructions[at].isSwitch && method.origins(at, method.instructions[at].regA!!).any { method.instructions[it].fieldRef?.name == field }
        }
    }
}

/** The new-instance that made the object in [register] at [index], and its constructor's arguments. */
internal fun construction(method: Method, index: Int, register: Int): Construction? {
    val created = method.origins(index, register).singleOrNull()?.takeIf { method.instructions[it].opcode == Opcode.NEW_INSTANCE }
        ?: return null
    val target = method.instructions[created].regA
    val init = (created + 1 until method.instructions.size).firstOrNull {
        val insn = method.instructions[it]
        insn.methodRef?.name == "<init>" && insn.invokeRegisters?.firstOrNull() == target
    } ?: return null
    val call = method.instructions[init]
    var word = 1
    val arguments = parameterTypes(call.methodRef!!.proto).withIndex().associate { (param, type) ->
        val register = call.invokeRegisters!![word]
        word += words(type)
        param to Argument(register, type, method.origins(init, register).singleOrNull() ?: -1)
    }
    return Construction(method.instructions[created].typeRef!!, call.methodRef!!.proto, init, arguments)
}

// A constructor's parameters by the instance field it stores each one in. Stores take only low
// registers, so high parameters arrive through moves.
private fun Method.parameterFields(): Map<Int, String> {
    var word = registersSize - insSize + 1
    val registers = parameterTypes.withIndex().associate { (param, type) -> (word to param).also { word += words(type) } }
    return instructions.indices.mapNotNull { at ->
        val insn = instructions[at]
        val field = insn.fieldRef?.takeIf { insn.opcode?.name?.startsWith("IPUT") == true } ?: return@mapNotNull null
        entryRegister(at, insn.regA!!)?.let(registers::get)?.let { it to field.name }
    }.toMap()
}

private fun Method.selectorCases(selectorField: String?): SelectorCases {
    if (selectorField == null) return SelectorCases(emptyMap(), null)
    val switch = instructions.indices.first { at ->
        instructions[at].isSwitch && origins(at, instructions[at].regA!!).any { instructions[it].fieldRef?.name == selectorField }
    }
    val jumps = jumps(switch)!!
    return SelectorCases(jumps.cases, jumps.fallsThrough)
}

private fun words(type: String) = if (type == "J" || type == "D") 2 else 1

/** The register holding parameter [index] on entry, past the receiver and wide parameters before it. */
internal fun Method.parameterRegister(index: Int) =
    registersSize - insSize + (if (isStatic) 0 else 1) + parameterTypes.take(index).sumOf(::words)

/** Whether the call at [at] takes its register [position] as its own class: the receiver, or a parameter of that type. */
internal fun Method.takesAsOwner(at: Int, position: Int): Boolean {
    val ref = instructions[at].methodRef!!
    val static = instructions[at].opcode == Opcode.INVOKE_STATIC || instructions[at].opcode == Opcode.INVOKE_STATIC_RANGE
    if (!static && position == 0) return true
    return parameterIndex(ref.proto, position - if (static) 0 else 1)?.let { parameterTypes(ref.proto)[it] == ref.definingClass } == true
}

/** The register a call at [at] passes as its parameter [index]. */
internal fun Method.argument(at: Int, index: Int): Int {
    val ref = instructions[at].methodRef!!
    val receiver = if (instructions[at].opcode == Opcode.INVOKE_STATIC || instructions[at].opcode == Opcode.INVOKE_STATIC_RANGE) 0 else 1
    return instructions[at].invokeRegisters!![receiver + parameterTypes(ref.proto).take(index).sumOf(::words)]
}

internal fun parameterTypes(proto: String): List<String> {
    val types = mutableListOf<String>()
    var at = 1
    while (proto[at] != ')') {
        val start = at
        while (proto[at] == '[') at++
        at = if (proto[at] == 'L') proto.indexOf(';', at) + 1 else at + 1
        types += proto.substring(start, at)
    }
    return types
}
