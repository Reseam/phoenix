// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.Method
import app.reseam.patch.dex.Opcode
import app.reseam.patch.dex.fieldRef
import app.reseam.patch.dex.jumps
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.opcode
import app.reseam.patch.dex.regA
import app.reseam.patch.dex.regB
import app.reseam.patch.dex.stringValue
import app.reseam.patch.dex.typeRef
import app.reseam.patch.method
import app.reseam.patch.methods
import app.reseam.patch.types.MethodRef

private const val LINKED_HASH_MAP = "Ljava/util/LinkedHashMap;"
private const val ARRAY_LIST = "Ljava/util/ArrayList;"
internal const val FUNCTION2 = "Lkotlin/jvm/functions/Function2;"

/** How a prop's registered wrapper hands its value over. */
internal sealed interface Kind {
    /** A value the batch reader decodes into [type] before the prop's lambda sees it. */
    data class Read(val type: String) : Kind

    /** A layout box the reader keeps as floats. */
    data object Rect : Kind

    /** The prop's index, which the lambda reads itself. */
    data object Index : Kind
}

/**
 * How Discord registers view props: its prop table, the builder registrations call with a prop's
 * name and a wrapper around its lambda, and how the dispatcher reads the value for each wrapper.
 */
internal class ViewPropStructure(bridge: Bridge) {
    private val bytecode = bridge.bytecode

    /** The view prop table, whose index is a prop's id in view ops and view records. */
    // Other initializers name some props too; the table's fills an array of exactly its names, which the class keeps.
    val table: List<String> = methods("view prop table") { name("<clinit>"); strings("accessibilityId", "swipeStages") }.all
        .filter { target -> bytecode.findClass(target.method.owner)!!.staticFields.any { it.fieldType == "[$STRING" } }
        .map { target -> target.method.instructions.mapNotNull { it.stringValue } to target.method.arraySize() }
        .asSequence().only("view prop table") { (names, size) -> names.size == size }.first

    private fun Method.arraySize() = instructions.indices.firstOrNull { instructions[it].opcode == Opcode.NEW_ARRAY }
        ?.let { constant(it, instructions[it].regB!!)?.toInt() }

    val ids = table.withIndex().associate { it.value to it.index }

    val builder = bytecode.classes.asSequence().only("registration builder") { type ->
        type.instanceFields.singleOrNull()?.fieldType == LINKED_HASH_MAP &&
            type.methods.count { it.proto == "($STRING$FUNCTION2)V" } >= 5
    }

    private val wrapperInterface = builder.methods.mapNotNull { it.parameterTypes.lastOrNull() }.distinct().asSequence()
        .only("wrapper interface") { type -> FRAMEWORK.none(type::startsWith) && bytecode.findClass(type)?.isInterface == true }

    // The wrapper a typed registration builds around its lambda.
    val typedWrappers: Map<String, String> = builder.methods.filter { it.parameterTypes.lastOrNull() == FUNCTION2 }
        .associate { method -> method.name + method.proto to method.instructions.first { it.opcode == Opcode.NEW_INSTANCE }.typeRef!! }

    private val dispatcher = method("view prop dispatcher") { params("[$wrapperInterface") }.method

    /** The field the dispatcher stores the name of the prop it applies in, from the prop table. */
    val keyField = dispatcher.instructions.indices.asSequence()
        .only("prop name field") { at ->
            val insn = dispatcher.instructions[at]
            insn.opcode == Opcode.IPUT_OBJECT && dispatcher.origins(at, insn.regA!!).singleOrNull()?.let { dispatcher.instructions[it].opcode == Opcode.AGET_OBJECT } == true
        }
        .let { dispatcher.instructions[it].fieldRef!! }

    private val reads = bytecode.classesImplementing(wrapperInterface).map { it.descriptor }.associateWith(::read)

    val kinds: Map<String, Kind> = reads.mapValues { (_, read) -> read.kind }

    /** The batch reader the dispatcher reads values with, by the prop's index. */
    val reader = reads.values.mapNotNull { it.call?.definingClass }.distinct().asSequence().only("batch reader") { true }

    private val readTypes = kinds.values.filterIsInstance<Kind.Read>().map { it.type }.distinct().asSequence()
    val classes = ValueClasses(
        number = readTypes.only("number type", ::isNumber),
        record = readTypes.only("record type") { isHolder(it, LINKED_HASH_MAP) },
        list = readTypes.only("list type") { isHolder(it, ARRAY_LIST) },
    )

    private class Read(val kind: Kind, val call: MethodRef?)

    // What a wrapper's branch in the dispatcher reads before it calls the lambda.
    private fun read(wrapper: String): Read {
        val check = dispatcher.instructions.indices.asSequence()
            .only("dispatch of $wrapper") { dispatcher.instructions[it].opcode == Opcode.INSTANCE_OF && dispatcher.instructions[it].typeRef == wrapper }
        val branch = dispatcher.jumps(check + 1)?.fallsThrough ?: check + 1
        val path = dispatcher.reachable(branch) { at -> dispatcher.instructions[at].methodRef?.let { it.definingClass == FUNCTION2 } == true }.toList()
        val call = path.firstNotNullOfOrNull { at ->
            dispatcher.instructions[at].methodRef?.takeIf { it.proto.startsWith("(I)") && it.definingClass != "Ljava/lang/Integer;" }
        }
        return when {
            call != null -> Read(Kind.Read(call.proto.substringAfter(')')), call)
            path.any { dispatcher.instructions[it].fieldRef?.fieldType == "[F" } -> Read(Kind.Rect, null)
            else -> Read(Kind.Index, null)
        }
    }

    private fun isNumber(type: String) = bytecode.findClass(type)?.methods?.map { it.proto }?.containsAll(listOf("()F", "()I", "()J")) == true

    private fun isHolder(type: String, holder: String) = bytecode.findClass(type)?.instanceFields?.any { it.fieldType == holder } == true
}

// The one element [predicate] accepts; Discord's structure changing fails the dump naming what moved.
internal fun <T> Sequence<T>.only(what: String, predicate: (T) -> Boolean): T =
    filter(predicate).toList().also { check(it.size == 1) { "view props: ${it.size} candidates for the $what" } }.single()
