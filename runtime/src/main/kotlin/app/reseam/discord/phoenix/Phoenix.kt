// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.gateway.Gateway
import app.reseam.discord.phoenix.rest.Rest

object Phoenix {
    @Volatile private var names: BridgeNames? = null
    @Volatile private var viewProps: ViewProps? = null
    @Volatile private var queue: ((ByteArray) -> Unit)? = null
    @Volatile private var caller: ((ByteArray) -> Unit)? = null

    // [props] names the view props by id; [table] names the host calls by id, both positional.
    fun install(table: Array<String>, props: Array<String>) {
        names = BridgeNames(table)
        viewProps = ViewProps(props)
        Rest.install()
        Gateway.install()
    }

    // [enqueue] sends Phoenix an event; [call] runs a host call of our own the way Phoenix runs its calls.
    fun connect(enqueue: (ByteArray) -> Unit, call: (ByteArray) -> Unit) {
        queue = enqueue
        caller = call
    }

    val installed get() = names != null

    fun gated(enabled: () -> Boolean, register: () -> Unit) = Gates.within(enabled, register)

    // For what several features share, whatever gate registers it first.
    fun ungated(register: () -> Unit) = Gates.within(null, register)

    internal val bridge get() = names ?: error("Phoenix.install has not run")

    internal val props get() = viewProps ?: error("Phoenix.install has not run")

    internal fun enqueue(frame: ByteArray) = queue!!(frame)

    internal fun call(frame: ByteArray) = caller!!(frame)
}

internal class BridgeNames(private val table: Array<String>) {
    private val byName = table.withIndex().associate { it.value to it.index }

    fun id(name: String) = byName[name] ?: error("this Discord build's bridge has no $name")

    fun name(id: Int) = table.getOrNull(id)
}

internal class ViewProps(private val names: Array<String>) {
    private val ids = names.withIndex().associate { it.value to it.index }

    fun id(name: String) = ids[name] ?: error("this Discord build's views have no prop $name")

    fun name(id: Int) = names.getOrNull(id)
}
