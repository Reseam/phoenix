// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.gateway

import android.util.Log
import app.reseam.discord.phoenix.Gates
import app.reseam.discord.phoenix.host.Host
import app.reseam.discord.phoenix.host.event.Ws
import app.reseam.discord.phoenix.json.DiscordObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject

open class GatewayEvent<T : DiscordObject>(val name: String, internal val view: (JSONObject) -> T)

private val EVENT_KEY = "\"t\":\"".toByteArray()

// Discord leads each dispatch with its event name, so the name is read without parsing the frame.
private const val EVENT_SCAN = 128

object Gateway {
    private val handlers = ConcurrentHashMap<String, CopyOnWriteArrayList<(JSONObject) -> Boolean>>()

    // The socket the gateway's READY came in on, so Phoenix's voice sockets are told apart.
    @Volatile private var socket: Int? = null

    internal fun install() = Gates.within(null) {
        Host.onEvent(Ws) { ws -> if (ws.event == "binary" && eventName(ws.payload) == Ready.name) socket = ws.id }
    }

    // Hands Phoenix [payload] as a dispatch of [event] from the gateway, one the server never sent.
    fun <T : DiscordObject> dispatch(event: GatewayEvent<T>, payload: T) {
        val frame = JSONObject().put("t", event.name).put("s", JSONObject.NULL).put("op", 0).put("d", payload.json)
        Host.send(Ws(id = socket ?: error("the gateway has not sent READY yet"), event = "binary", payload = frame.toString().toByteArray()))
    }

    // A handler returns false to drop the event.
    fun <T : DiscordObject> on(event: GatewayEvent<T>, handler: (T) -> Boolean) {
        val enabled = Gates.current()
        handlers.getOrPut(event.name, ::CopyOnWriteArrayList) += { payload -> !enabled() || handler(event.view(payload)) }
    }

    fun <T : DiscordObject> edit(event: GatewayEvent<T>, edit: (T) -> Unit) = on(event) { edit(it); true }

    fun drop(event: GatewayEvent<*>) = on(event) { false }

    // [inflated] is false for a binary frame Java left compressed for Phoenix.
    fun inbound(kind: String, frame: ByteArray, inflated: Boolean): ByteArray? {
        if (kind == "binary" && !inflated) return frame
        val event = eventName(frame) ?: return frame
        val registered = handlers[event] ?: return frame
        return try {
            val json = JSONObject(String(frame, Charsets.UTF_8))
            // Null and array payloads reach handlers as an empty view.
            val payload = json.optJSONObject("d") ?: JSONObject()
            if (registered.all { it(payload) }) json.toString().toByteArray() else null
        } catch (e: RuntimeException) {
            Log.w("Reseam", "phoenix gateway: a $event handler failed; delivering it unchanged", e)
            frame
        }
    }

    private fun eventName(frame: ByteArray): String? {
        val limit = minOf(frame.size, EVENT_SCAN) - EVENT_KEY.size
        val start = (0..limit).firstOrNull { at -> EVENT_KEY.indices.all { frame[at + it] == EVENT_KEY[it] } } ?: return null
        val name = start + EVENT_KEY.size
        val end = (name until frame.size).firstOrNull { frame[it] == '"'.code.toByte() } ?: return null
        return String(frame, name, end - name, Charsets.US_ASCII)
    }
}
