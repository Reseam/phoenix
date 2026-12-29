// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.host

import app.reseam.discord.phoenix.Phoenix
import app.reseam.discord.phoenix.WireValue
import app.reseam.discord.phoenix.optional
import app.reseam.discord.phoenix.put

/** A call or event on the host bridge, as a view over its frame's record and the bytes after it. */
interface HostMessage {
    val record: WireValue.Record

    var payload: ByteArray
}

interface HostCall : HostMessage

interface HostEvent : HostMessage {
    val eventName: String
}

open class HostMethod<T : HostCall>(val name: String, internal val view: (WireValue.Record, ByteArray) -> T)

open class HostEventType<T : HostEvent>(val name: String, internal val view: (WireValue.Record, ByteArray) -> T)

// What a module answers a call with: a record, by bridge field name, and the bytes after it.
class HostReply internal constructor(internal val record: WireValue.Record, val payload: ByteArray) {
    operator fun get(name: String): WireValue? = record.optional(name)

    operator fun set(name: String, value: WireValue?) = record.put(name, value)

    override fun toString() = record.fields.entries.joinToString { (id, value) -> "${Phoenix.bridge.name(id)}=$value" }
}
