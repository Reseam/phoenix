// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.host

import app.reseam.discord.phoenix.HostFrame
import app.reseam.discord.phoenix.WireValue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

// Hooks on one bridge name, which all read its frames through the view the first one registered.
internal class Hooked<V, H>(private val view: (WireValue.Record, ByteArray) -> V) {
    val hooks = CopyOnWriteArrayList<H>()

    fun view(frame: HostFrame) = view(frame.record(), frame.body)
}

internal class Hooks<V, H> {
    private val byName = ConcurrentHashMap<String, Hooked<V, H>>()

    fun add(name: String, view: (WireValue.Record, ByteArray) -> V, hook: H) {
        byName.computeIfAbsent(name) { Hooked(view) }.hooks += hook
    }

    operator fun get(name: String?) = name?.let(byName::get)
}
