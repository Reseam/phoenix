// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.BytecodeScope
import app.reseam.patch.dex.DexClass
import app.reseam.patch.dex.Method
import app.reseam.patch.dex.methodRef
import app.reseam.patch.dex.stringValue

internal const val FUNCTION0 = "Lkotlin/jvm/functions/Function0;"
internal const val FUNCTION1 = "Lkotlin/jvm/functions/Function1;"

private val NAME_ENTRY = Regex("^(\\S+) (\\d+)$")

/** The pieces of Phoenix's Java bridge the extractor reads: its name table, module interface and argument reader. */
internal class Bridge(val bytecode: BytecodeScope) {
    /** The id -> name table Phoenix and Java share, kept as "<name> <id>" strings. */
    val names: Map<Int, String> = bytecode.classes.asSequence()
        .flatMap { it.directMethods }
        .filter { it.isStatic && it.proto == "()[Ljava/lang/String;" }
        .map { method -> method.instructions.mapNotNull { insn -> insn.stringValue?.let(NAME_ENTRY::matchEntire) } }
        .maxBy { it.size }
        .associate { it.groupValues[2].toInt() to it.groupValues[1] }

    val moduleInterface = bytecode.classes.single(::isModuleInterface)

    val dispatch = moduleInterface.methods.single { it.parameterTypes.size == 3 }

    val reader = dispatch.parameterTypes[1]

    // Of the reader's int methods, only the tagged one reads a value; the others read tags and lengths.
    val intReader = bytecode.findClass(reader)!!.methods.single { method ->
        method.proto == "()I" && method.instructions.any { it.methodRef?.let { ref -> ref.definingClass == reader && ref.proto == "()J" } == true }
    }.name

    private val refs = mutableMapOf<String, Boolean>()

    /** Kotlin's Ref cells (object, int, boolean, ...), which decoders fill: one field, in kotlin.jvm.internal. */
    fun isRef(type: String?) = type != null && refs.getOrPut(type) {
        type.startsWith("Lkotlin/jvm/internal/") && bytecode.findClass(type)?.instanceFields?.size == 1
    }

    /** What the extractor could not read exactly, by where; a dump with any fails. */
    val failures = mutableListOf<String>()

    fun fail(where: String, reason: String): WireType {
        failures += "$where: $reason"
        return WireType.Unread
    }

    fun isReaderCall(method: Method, at: Int, proto: String) =
        method.instructions[at].methodRef?.let { it.definingClass == reader && it.proto == proto } == true

    private fun isModuleInterface(type: DexClass) = type.isInterface &&
        type.methods.any { it.name == "getName" && it.proto == "()Ljava/lang/String;" } &&
        type.methods.any { it.name == "destroy" && it.proto == "()V" } &&
        type.methods.any { it.parameterTypes.size == 3 && it.parameterTypes[0] == "I" && it.parameterTypes[2] == "[B" }
}
