// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.discord.Message
import app.reseam.discord.phoenix.gateway.Gateway
import app.reseam.discord.phoenix.gateway.MessageCreate
import app.reseam.discord.phoenix.gateway.MessageUpdate
import app.reseam.discord.phoenix.rest.ListMessages
import app.reseam.discord.phoenix.rest.Rest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONException

// An update carries only changed fields, so a callback reading a missing one skips it.
object Messages {
    private val edits = CopyOnWriteArrayList<(Message) -> Unit>()
    private val hidden = CopyOnWriteArrayList<(Message) -> Boolean>()
    private val installed = AtomicBoolean()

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
            Gateway.on(MessageCreate, ::shown)
            Gateway.on(MessageUpdate, ::shown)
            Rest.onResponse(ListMessages) { history -> history.body.removeAll { !shown(it) } }
        }
    }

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
