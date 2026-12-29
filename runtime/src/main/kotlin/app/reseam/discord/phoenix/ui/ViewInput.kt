// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

import app.reseam.discord.phoenix.Phoenix
import app.reseam.discord.phoenix.WireValue
import java.util.concurrent.CopyOnWriteArrayList

/** The events users make on Java's views on their way to Phoenix, and the handlers that see them first. */
internal class ViewInput(private val tree: ViewTree) {
    private class Listener(val match: ViewMatch, val event: String, val enabled: () -> Boolean, val handler: (View, WireValue) -> Boolean)

    private val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile private var sender: ((ByteArray) -> Unit)? = null
    private val unsent = mutableListOf<ByteArray>()

    fun on(match: ViewMatch, event: String, enabled: () -> Boolean, handler: (View, WireValue) -> Boolean) {
        listeners += Listener(match, event, enabled, handler)
    }

    // The events a handler is listening for on [view].
    fun handled(view: View) = listeners.filter { it.enabled() && it.match.matches(view) }.map { it.event }.distinct()

    fun send(view: View, event: String, value: WireValue) = send(frame(view, event, value))

    fun emit(view: View, event: String, value: WireValue) {
        dispatch(frame(view, event, value))?.let(::send)
    }

    // Java tells Phoenix's dispatch handle only with its first event, so earlier sends wait for it.
    fun connect(send: (ByteArray) -> Unit) {
        sender = send
        unsent.forEach(send)
        unsent.clear()
    }

    // The events in [frame] that no handler takes, or null when none are left.
    fun dispatch(frame: ByteArray): ByteArray? {
        val batch = EventBatch.parse(frame) ?: return frame
        val kept = batch.elements.filter { element ->
            val event = ViewEvent.parse(element) ?: return@filter true
            val name = Phoenix.props.name(event.event)
            if (name == "exitEnd") tree.exited(event.node)
            val view = tree.nodes[event.node]?.let { View(tree, it) } ?: return@filter true
            listeners.filter { it.event == name && it.enabled() && it.match.matches(view) }.all { it.handler(view, event.value) }
        }
        return when (kept.size) {
            batch.elements.size -> frame
            0 -> null
            else -> EventBatch(kept).encode()
        }
    }

    private fun send(frame: ByteArray) = sender?.invoke(frame) ?: run { unsent += frame }

    private fun frame(view: View, event: String, value: WireValue) =
        EventBatch(listOf(ViewEvent(view.id, Phoenix.props.id(event), value).encode())).encode()
}
