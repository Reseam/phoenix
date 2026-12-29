// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.discord.Message
import app.reseam.discord.phoenix.gateway.Gateway
import app.reseam.discord.phoenix.gateway.MessageCreate
import app.reseam.discord.phoenix.gateway.MessageUpdate
import app.reseam.discord.phoenix.host.SavedRows
import app.reseam.discord.phoenix.rest.ListMessages
import app.reseam.discord.phoenix.rest.Rest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONException
import org.json.JSONObject

// An update carries only changed fields, so a callback reading a missing one skips it.
object Messages {
    private val received = CopyOnWriteArrayList<(Message) -> Unit>()
    private val histories = CopyOnWriteArrayList<(ListMessages, MutableList<Message>) -> Unit>()
    private val edits = CopyOnWriteArrayList<(Message) -> Unit>()
    private val hidden = CopyOnWriteArrayList<(Message) -> Boolean>()
    private val installed = AtomicBoolean()

    // [receive] sees each message as Discord sent it, before anything is hidden or edited, and copies what it keeps.
    fun onReceived(receive: (Message) -> Unit) {
        val enabled = Gates.current()
        received += { if (enabled()) receive(it) }
        install()
    }

    // [read] sees the messages Phoenix loads from the chats it saved, which it shows without asking Discord.
    fun onSaved(read: (Message) -> Unit) {
        val enabled = Gates.current()
        Gates.within(null) {
            SavedRows("messages") { value -> if (enabled()) applies { read(Message(JSONObject(String(value, Charsets.UTF_8)))) } }
        }
    }

    // [fill] adds messages to the history a request loads, which are hidden and edited like Discord's own.
    fun onHistory(fill: (ListMessages, MutableList<Message>) -> Unit) {
        val enabled = Gates.current()
        histories += { request, history -> if (enabled()) fill(request, history) }
        install()
    }

    // Hands Phoenix [message] as a new one, hidden and edited like one Discord sent.
    fun dispatch(message: MessageCreate) {
        if (shown(message)) Gateway.dispatch(MessageCreate, message)
    }

    fun edit(edit: (Message) -> Unit) {
        val enabled = Gates.current()
        edits += { if (enabled()) edit(it) }
        install()
    }

    fun hide(predicate: (Message) -> Boolean) {
        val enabled = Gates.current()
        hidden += { enabled() && predicate(it) }
        install()
    }

    private fun install() {
        if (!installed.compareAndSet(false, true)) return
        Gates.within(null) {
            Gateway.on(MessageCreate) { receive(it); shown(it) }
            Gateway.on(MessageUpdate) { receive(it); shown(it) }
            Rest.onResponse(ListMessages) { request, history ->
                history.body.forEach(::receive)
                histories.forEach { it(request, history.body) }
                history.body.removeAll { !shown(it) }
            }
        }
    }

    private fun receive(message: Message) = received.forEach { receive -> applies { receive(message) } }

    private fun shown(message: Message): Boolean {
        if (hidden.any { applies { it(message) } == true }) return false
        edits.forEach { edit -> applies { edit(message) } }
        return true
    }

    private fun <T> applies(callback: () -> T): T? = try {
        callback()
    } catch (e: JSONException) {
        null
    }
}
