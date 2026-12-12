// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.host

import android.util.Log
import app.reseam.discord.phoenix.CALL
import app.reseam.discord.phoenix.EVENT
import app.reseam.discord.phoenix.Gates
import app.reseam.discord.phoenix.HostFrame
import app.reseam.discord.phoenix.Phoenix
import app.reseam.discord.phoenix.WireValue
import app.reseam.discord.phoenix.host.event.Http
import app.reseam.discord.phoenix.optional
import app.reseam.discord.phoenix.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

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

// The record a module answers a call with, by bridge field name.
class HostReply internal constructor(internal val record: WireValue.Record) {
    operator fun get(name: String): WireValue? = record.optional(name)

    operator fun set(name: String, value: WireValue?) = record.put(name, value)

    override fun toString() = record.fields.entries.joinToString { (id, value) -> "${Phoenix.bridge.name(id)}=$value" }
}

// Phoenix numbers its requests from 1, so ours take ids it never reaches.
private const val FIRST_OWN_REQUEST = 1 shl 30

// Hooks on one bridge name, which all read its frames through the view the first one registered.
private class Hooked<V, H>(private val view: (WireValue.Record, ByteArray) -> V) {
    val hooks = CopyOnWriteArrayList<H>()

    fun view(frame: HostFrame) = view(frame.record(), frame.body)
}

private class Hooks<V, H> {
    private val byName = ConcurrentHashMap<String, Hooked<V, H>>()

    fun add(name: String, view: (WireValue.Record, ByteArray) -> V, hook: H) {
        byName.computeIfAbsent(name) { Hooked(view) }.hooks += hook
    }

    operator fun get(name: String?) = name?.let(byName::get)
}

object Host {
    private val calls = Hooks<HostCall, (HostCall) -> Boolean>()
    private val replies = Hooks<HostCall, (HostCall, HostReply) -> Unit>()
    private val events = Hooks<HostEvent, (HostEvent) -> Unit>()
    private val takers = Hooks<HostEvent, (HostEvent) -> Boolean>()
    private val awaiting = ConcurrentHashMap<String, ConcurrentHashMap<Int, (HostEvent) -> Unit>>()
    private val nextRequest = AtomicInteger(FIRST_OWN_REQUEST)
    private val held = ThreadLocal<MutableList<ByteArray>>()

    // A handler returns false to take the call, so the module never runs it.
    @Suppress("UNCHECKED_CAST")
    fun <T : HostCall> on(method: HostMethod<T>, handler: (T) -> Boolean) {
        val enabled = Gates.current()
        calls.add(method.name, method.view) { !enabled() || handler(it as T) }
    }

    fun <T : HostCall> edit(method: HostMethod<T>, edit: (T) -> Unit) = on(method) { edit(it); true }

    @Suppress("UNCHECKED_CAST")
    fun <T : HostEvent> onEvent(type: HostEventType<T>, handler: (T) -> Unit) {
        val enabled = Gates.current()
        events.add(type.name, type.view) { if (enabled()) handler(it as T) }
    }

    // [handler] edits what the module answers a call with, before Phoenix reads it.
    @Suppress("UNCHECKED_CAST")
    fun <T : HostCall> onReply(method: HostMethod<T>, handler: (T, HostReply) -> Unit) {
        val enabled = Gates.current()
        replies.add(method.name, method.view) { call, reply -> if (enabled()) handler(call as T, reply) }
    }

    // A taker returns true to take the event, so Phoenix never sees it.
    @Suppress("UNCHECKED_CAST")
    fun <T : HostEvent> take(type: HostEventType<T>, taker: (T) -> Boolean) {
        val enabled = Gates.current()
        takers.add(type.name, type.view) { enabled() && taker(it as T) }
    }

    // Runs [call] in Discord's module, as Phoenix would; what it answers comes back as events.
    fun <T : HostCall> call(method: HostMethod<T>, call: T) {
        val module = Phoenix.bridge.id(method.name.substringBefore('.'))
        Phoenix.call(HostFrame(CALL, module, Phoenix.bridge.id(method.name), 0, call.record, call.payload).encode())
    }

    fun isOwn(request: Int) = request >= FIRST_OWN_REQUEST

    /**
     * [call]s what [build] makes for a request id of our own. The [answer] event whose [id] is that
     * request goes to [answered] and never reaches Phoenix.
     */
    @Suppress("UNCHECKED_CAST")
    fun <C : HostCall, E : HostEvent> request(method: HostMethod<C>, answer: HostEventType<E>, id: (E) -> Int, build: (request: Int) -> C, answered: (E) -> Unit) {
        val request = nextRequest.getAndIncrement()
        awaiting.computeIfAbsent(answer.name) {
            ConcurrentHashMap<Int, (HostEvent) -> Unit>().also { waiting ->
                Gates.within(null) { take(answer) { event -> waiting.remove(id(event))?.invoke(event) != null } }
            }
        }[request] = { answered(it as E) }
        call(method, build(request))
    }

    fun send(event: HostEvent) {
        val frame = HostFrame(EVENT, 0, Phoenix.bridge.id(event.eventName), 0, event.record, event.payload).encode()
        val waiting = held.get()
        if (waiting != null) waiting += frame else Phoenix.enqueue(frame)
    }

    fun invoke(frame: ByteArray): ByteArray? {
        val name = HostFrame.callMethod(frame)?.let(Phoenix.bridge::name)
        val hooked = calls[name] ?: return frame
        val call = HostFrame.parse(frame)!!
        return try {
            val typed = hooked.view(call)
            if (!hooked.hooks.all { it(typed) }) return null
            call.encode(typed, unchanged = frame)
        } catch (e: RuntimeException) {
            Log.w("Reseam", "phoenix host: a $name handler failed; running the call unchanged", e)
            frame
        }
    }

    fun reply(frame: ByteArray, reply: ByteArray?): ByteArray? {
        val hooked = replies[HostFrame.callMethod(frame)?.let(Phoenix.bridge::name)] ?: return reply
        val answer = reply?.let(HostFrame::parse) ?: return reply
        val typed = hooked.view(HostFrame.parse(frame)!!)
        val record = answer.record()
        hooked.hooks.forEach { it(typed, HostReply(record)) }
        return answer.with(record, answer.body).encode()
    }

    // Null when a taker took the event. Phoenix reads its queue in order, so events the handlers send
    // wait for [delivered] to follow the event they answer.
    fun deliver(frame: ByteArray): ByteArray? {
        held.set(mutableListOf())
        val kept = handle(frame)
        if (kept == null) delivered()
        return kept
    }

    // The host has queued the event [deliver] passed on.
    fun delivered() {
        val waiting = held.get() ?: return
        held.remove()
        waiting.forEach(Phoenix::enqueue)
    }

    private fun handle(frame: ByteArray): ByteArray? {
        val event = HostFrame.parse(frame)?.takeIf { it.kind == EVENT } ?: return frame
        val name = Phoenix.bridge.name(event.method)
        takers[name]?.let { hooked -> hooked.view(event).let { typed -> if (hooked.hooks.any { it(typed) }) return null } }
        val hooked = events[name] ?: return frame
        return try {
            val typed = hooked.view(event)
            hooked.hooks.forEach { it(typed) }
            event.encode(typed, unchanged = frame)
        } catch (e: RuntimeException) {
            Log.w("Reseam", "phoenix host: a $name handler failed; delivering it unchanged", e)
            frame
        }
    }

    fun describe(frame: ByteArray): String {
        val call = HostFrame.parse(frame) ?: return "not a host frame (${frame.size} bytes)"
        return "${Phoenix.bridge.name(call.method) ?: "method ${call.method}"} call=${call.call} payload=${call.body.size}B"
    }

    // [unchanged] when the handlers left [message] as the frame holds it.
    private fun HostFrame.encode(message: HostMessage, unchanged: ByteArray) =
        if (message.record == record() && message.payload.contentEquals(body)) unchanged else with(message.record, message.payload).encode()
}

fun Networking.Request.respond(status: Int, body: ByteArray = ByteArray(0)) = Host.send(Http(id = id, status = status, payload = body))
