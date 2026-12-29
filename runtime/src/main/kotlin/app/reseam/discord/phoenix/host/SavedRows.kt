// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.host

import app.reseam.discord.phoenix.WireReader
import app.reseam.discord.phoenix.host.event.Scanned
import java.util.concurrent.ConcurrentHashMap

/** Reads along as Phoenix loads rows from [table] of the database it keeps on the phone. */
internal class SavedRows(private val table: String, private val read: (value: ByteArray) -> Unit) {
    private val scans = ConcurrentHashMap.newKeySet<Int>()

    init {
        Host.onReply(Database.Get) { call, reply -> if (call.table == table && reply.payload.isNotEmpty()) read(reply.payload) }
        Host.onReply(Database.GetMany) { call, reply -> if (call.table == table) rows(reply.payload) }
        Host.onReply(Database.Scan) { call, reply -> if (call.table == table && !call.keysOnly) rows(reply.payload) }
        Host.edit(Database.ScanAsync) { if (it.table == table && !it.keysOnly) scans += it.id }
        Host.onEvent(Scanned) { if (scans.remove(it.id)) rows(it.payload) }
    }

    // Each row is its key and its value, both led by their length.
    private fun rows(payload: ByteArray) {
        val reader = WireReader(payload)
        while (reader.hasRemaining) {
            reader.skip(reader.count())
            read(reader.bytes(reader.count()))
        }
    }
}
