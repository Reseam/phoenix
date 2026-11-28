// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.fieldRef
import app.reseam.patch.dex.invokeRegisters
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.referencedRegisters
import app.reseam.patch.dex.regA
import app.reseam.patch.dex.stringValue
import app.reseam.patch.method
import app.reseam.patch.methods
import app.reseam.patch.types.MethodRef

private const val ITERABLE = "Ljava/lang/Iterable;"
private const val LAMBDA = "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"

/** A view prop Java applies, with its type and its id in the view prop table. */
internal class ViewProp(val name: String, val id: Int, val type: WireType)

/**
 * The view props Java applies, typed from how it reads each one. Discord registers every prop by
 * name with a wrapper whose type picks the batch reader (a boolean, a string, a number, a record, a
 * list, or a value of any kind) and a lambda that reads the value further, which [ViewValues] types.
 */
internal class ViewProps(private val bridge: Bridge) {
    private val bytecode = bridge.bytecode
    private val structure = ViewPropStructure(bridge)
    private val builder = structure.builder
    private val ids = structure.ids

    private val values = ViewValues(bridge, structure.numberType, structure.recordType, structure.listType, ids)

    fun props(): List<ViewProp> = builder.methods.asSequence()
        .filter { parameterTypes(it.proto).let { params -> params.size == 2 && params[0] in setOf(STRING, ITERABLE) } }
        .flatMap { registration -> methods("view prop registrations") { calls(MethodRef(builder.descriptor, registration.name, registration.proto)) }.all }
        .map { it.method }
        .filter { it.owner != builder.descriptor }
        .distinctBy { it.descriptor }
        .flatMap { method -> method.instructions.indices.filter { isRegistration(method, it) }.map { method to it } }
        .flatMap { (method, at) -> registered(method, at) }
        .groupBy({ it.first }, { it.second })
        .map { (name, types) ->
            val type = types.reduce(::merge)
            ViewProp(name, ids[name] ?: -1.also { bridge.fail("view prop $name", "it is not in the view prop table") }, type)
        }
        .sortedBy { it.id }
        .toList()

    private fun isRegistration(method: Method, at: Int) = method.instructions[at].methodRef?.let { ref ->
        ref.definingClass == builder.descriptor && parameterTypes(ref.proto).let { it.size == 2 && it[0] in setOf(STRING, ITERABLE) }
    } == true

    // Each name a builder call registers, with the type its wrapper and lambda give it.
    private fun registered(method: Method, at: Int): List<Pair<String, WireType>> {
        val ref = method.instructions[at].methodRef!!
        val where = "${method.owner}->${method.name} at $at"
        val names = names(method, at, method.argument(at, 0), where)
        val handler = method.argument(at, 1)
        val (wrapper, lambda) = structure.typedWrappers[ref.name + ref.proto]?.let { it to construction(method, at, handler) } ?: run {
            val built = construction(method, at, handler) ?: return names.map { it to bridge.fail("view prop $it", "its wrapper is not built in place") }
            built.type to built.arguments.values.singleOrNull { it.type == FUNCTION2 }?.let { construction(method, built.init, it.register) }
        }
        return names.map { it to type(structure.kinds[wrapper], method, lambda, it) }
    }

    private fun names(method: Method, at: Int, register: Int, where: String): List<String> =
        constants(method, at, register)?.takeIf { it.isNotEmpty() } ?: emptyList<String>().also { bridge.fail(where, "its prop names are not constants") }

    // The constant strings a value holds: one string, or a set or list of them built from a filled
    // array, in place or in the initializer of the static field it is read from.
    private fun constants(method: Method, at: Int, register: Int): List<String>? {
        val site = method.origins(at, register).singleOrNull() ?: return null
        val insn = method.instructions[site]
        insn.stringValue?.let { return listOf(it) }
        return when {
            insn.opcode == Opcode.SGET_OBJECT -> insn.fieldRef?.let { field ->
                val clinit = bytecode.findClass(field.definingClass)?.method("<clinit>", "()V") ?: return null
                val store = clinit.instructions.indices.lastOrNull { clinit.instructions[it].opcode == Opcode.SPUT_OBJECT && clinit.instructions[it].fieldRef == field }
                store?.let { constants(clinit, it, clinit.instructions[it].regA!!) }
            }
            insn.opcode?.isMoveResult == true -> {
                val producer = method.instructions[site - 1]
                val registers = producer.invokeRegisters ?: producer.referencedRegisters
                if (producer.opcode == Opcode.FILLED_NEW_ARRAY || producer.opcode == Opcode.FILLED_NEW_ARRAY_RANGE) {
                    registers.map { method.constantString(site - 1, it) ?: return null }
                } else {
                    registers.singleOrNull()?.let { constants(method, site - 1, it) }
                }
            }
            else -> null
        }
    }


    // A prop's type when the lambda applies [name], which Java stores where the lambda reads it.
    private fun type(kind: Kind?, method: Method, lambda: Construction?, name: String): WireType {
        val where = "view prop $name"
        val key = Key(name, Source.Field(structure.keyField))
        val body = lambda?.let { bridge.lambdaBody(method, it, LAMBDA) } ?: return bridge.fail(where, "its lambda has no body")
        return when (kind) {
            Kind.Rect -> WireType.Rect
            Kind.Index -> values.indexed(body.invoke, body.start, body.others, body.invoke.parameterRegister(1), structure.reader, key, where)
            is Kind.Read -> when (kind.type) {
                "Ljava/lang/Boolean;" -> WireType.Scalar.BOOLEAN
                STRING -> WireType.Scalar.STRING
                // The number reader decoded it, so it is a number even where the lambda reads no width.
                structure.numberType -> values.of(body.invoke, body.start, body.others, body.invoke.parameterRegister(1), key, where)
                    .takeUnless { it == WireType.Dynamic } ?: WireType.Scalar.DOUBLE
                else -> values.of(body.invoke, body.start, body.others, body.invoke.parameterRegister(1), key, where)
            }
            null -> bridge.fail(where, "its wrapper is not one the dispatcher reads")
        }
    }


}
