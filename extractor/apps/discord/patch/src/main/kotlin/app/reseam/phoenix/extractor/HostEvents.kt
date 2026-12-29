// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.phoenix.extractor

import app.reseam.patch.dex.DexClass
import app.reseam.patch.dex.literal

private const val GUEST_HOST = "Lcom/discord/nativeapp/leyline/bridge/GuestHost;"

/** The events Java sends Phoenix, each with the record its class writes. */
internal class HostEvents(private val bridge: Bridge) {
    // GuestHost queues an event through a static method taking the event as its second parameter.
    private val eventInterface = bridge.bytecode.findClass(GUEST_HOST)!!.directMethods
        .filter { it.isStatic && it.parameterTypes.firstOrNull() == GUEST_HOST && it.parameterTypes.size > 2 }
        .mapNotNull { bridge.bytecode.findClass(it.parameterTypes[1]) }
        .single(::isEventInterface)

    private val id = eventInterface.methods.single { it.proto == "()I" }
    private val write = eventInterface.methods.single { it.returnType == "V" }
    private val records = EventRecords(bridge, write.parameterTypes.single())

    fun events(): List<HostEvent> = bridge.bytecode.classesImplementing(eventInterface.descriptor).mapNotNull { event ->
        val id = event.method(id.name, id.proto)?.instructions?.firstNotNullOfOrNull { it.literal }?.toInt() ?: return@mapNotNull null
        val name = bridge.names[id] ?: return@mapNotNull null
        val method = event.method(write.name, write.proto) ?: return@mapNotNull null
        val record = records.written(method, name) as? WireType.Record ?: return@mapNotNull null.also { bridge.fail(name, "it writes no record") }
        HostEvent(name, id, record.fields)
    }.sortedBy { it.id }

    private fun isEventInterface(type: DexClass) = type.isInterface && type.methods.size == 2 &&
        type.methods.any { it.proto == "()I" } && type.methods.any { it.returnType == "V" && it.parameterTypes.size == 1 }
}
