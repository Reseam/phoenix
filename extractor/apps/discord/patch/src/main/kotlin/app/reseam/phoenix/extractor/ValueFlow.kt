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
import app.reseam.patch.methods
import app.reseam.patch.types.FieldRef

/** Where a call hands a traced value: the method, the code it runs, the parameter, and the prop's name if handed along. */
internal class Callee(val method: Method, val start: Int, val others: Set<Int>, val value: Source, val key: Key?)

/**
 * Where the call at [at] takes the value it is handed as register [position]. A merged lambda runs
 * only the body its receiver's selector picks, so one built where that cannot be read is no callee.
 */
internal fun Bridge.callee(method: Method, at: Int, position: Int, key: Key?): Callee? {
    val ref = method.instructions[at].methodRef!!
    val callee = bytecode.findClass(ref.definingClass)?.method(ref.name, ref.proto)?.takeIf { it.instructions.isNotEmpty() } ?: return null
    val receiver = if (callee.isStatic) 0 else 1
    val parameter = parameterIndex(ref.proto, position - receiver) ?: return null
    val args = method.instructions[at].invokeRegisters!!
    val name = key?.let { known ->
        args.indices.firstOrNull { method.from(at, args[it], known.holder) }?.let { parameterIndex(ref.proto, it - receiver) }
            ?.let { Key(known.name, Source.Parameter(callee.parameterRegister(it))) }
            ?: known.takeIf { it.holder is Source.Field }
    }
    val body = if (callee.isStatic) null else built(method, at, args[0])
        ?.let { (site, made) -> lambdaBody(site, made, ref.proto) }?.takeIf { it.invoke.descriptor == callee.descriptor }
    if (body == null && isMerged(callee)) return null
    return Callee(callee, body?.start ?: 0, body?.others.orEmpty(), Source.Parameter(callee.parameterRegister(parameter)), name)
}

/**
 * Where [field] is read, when one store outside a constructor writes it, so every read is of what
 * that store keeps. Storing null only clears it. A constructor's store is a capture: each instance holds what its construction passed.
 */
internal fun readers(field: FieldRef): List<Pair<Method, Int>>? {
    val sites = accessors(field).flatMap { method -> method.instructions.indices.filter { method.instructions[it].fieldRef == field }.map { method to it } }
    val writers = sites.filter { (method, at) -> method.instructions[at].opcode == Opcode.IPUT_OBJECT && method.constant(at, method.instructions[at].regA!!) != 0L }
    if (writers.size != 1 || writers.single().first.name == "<init>") return null
    return sites.filter { (method, at) -> method.instructions[at].opcode == Opcode.IGET_OBJECT }
}

/** Where the value kept under [key] in the map [field] holds is taken out of it. */
internal fun kept(field: FieldRef, key: String): List<Pair<Method, Int>> = accessors(field).flatMap { method ->
    method.instructions.indices.filter { at ->
        val insn = method.instructions[at]
        insn.methodRef?.name == "get" && insn.methodRef!!.proto == "($OBJECT)$OBJECT" &&
            insn.invokeRegisters!!.let { (map, name) -> method.from(at, map, Source.Field(field)) && method.constantString(at, name) == key }
    }.map { method to it }
}

private fun accessors(field: FieldRef): List<Method> =
    methods("accessors of ${field.name}") { accesses { owner(field.definingClass); name(field.name); type(field.fieldType) } }.all
        .map { it.method }.distinctBy { it.descriptor }

// Whether a helper returns an element of the collection the call hands it as register [position], as `getOrNull` does.
internal fun Bridge.returnsElement(method: Method, at: Int, position: Int): Boolean {
    val ref = method.instructions[at].methodRef!!
    val callee = bytecode.findClass(ref.definingClass)?.method(ref.name, ref.proto) ?: return false
    val parameter = parameterIndex(ref.proto, position - if (callee.isStatic) 0 else 1) ?: return false
    val collection = Source.Parameter(callee.parameterRegister(parameter))
    return callee.instructions.indices.any { ret ->
        callee.instructions[ret].opcode == Opcode.RETURN_OBJECT && callee.origins(ret, callee.instructions[ret].regA!!).any { site ->
            callee.producer(site)?.takeIf { it.methodRef!!.name == "get" }?.let { callee.from(site - 1, it.invokeRegisters!!.first(), collection) } == true
        }
    }
}
