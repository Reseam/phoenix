// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.host.Host
import app.reseam.discord.phoenix.host.Networking
import app.reseam.discord.phoenix.host.event.Http
import app.reseam.discord.phoenix.host.respond
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

// Handlers are process-wide, so each test class keeps to its own requests.
private const val URL = "https://host.test/patch"

class HostTest {
    private val sent = mutableListOf<ByteArray>()

    private val table = positional(
        2 to "Networking", 168 to "Networking.request", 169 to "Networking.cancel", 170 to "Networking.upload", 52 to "@http",
        417 to "id", 421 to "method", 422 to "url", 423 to "headers", 424 to "responseHeaders", 425 to "redirects", 426 to "access",
        430 to "status", 431 to "error", 432 to "fileError", 433 to "failure", 1280 to "setCookies", 2118 to "progress", 999 to "unknown",
    )

    @BeforeTest
    fun install() {
        Phoenix.install(table, emptyArray())
        Phoenix.connect(enqueue = { sent += it }, call = {})
    }

    private fun call(method: Int, args: WireValue.Record, body: ByteArray = ByteArray(0)) =
        HostFrame(CALL, 2, method, 7, args, body).encode()

    private fun request(url: String) = WireValue.Record(
        linkedMapOf(
            417 to wire(5),
            421 to wire("POST"),
            422 to wire(url),
            423 to wire(listOf("a" to "b")) { wire(it, ::wire, ::wire) },
            999 to wire(42),
        ),
    )

    @Test
    fun `a handler rewrites a call in place and fields the schema lacks pass through`() {
        Host.on(Networking.Request) { call ->
            if (call.url == URL) {
                assertEquals(listOf("a" to "b"), call.headers)
                call.url += "?patched"
            }
            true
        }
        val out = HostFrame.parse(Host.invoke(call(168, request(URL), byteArrayOf(1, 2)))!!)!!

        val args = out.record()
        assertEquals("$URL?patched", args.fields.getValue(422).string())
        assertEquals(42, args.fields.getValue(999).int())
        assertEquals(listOf(417, 421, 422, 423, 999), args.fields.keys.toList())
        assertContentEquals(byteArrayOf(1, 2), out.body)
        assertEquals(7, out.call)
    }

    @Test
    fun `a handler takes a call and answers it, and calls no handler takes pass through untouched`() {
        Host.on(Networking.Cancel) { false }
        assertNull(Host.invoke(call(169, WireValue.Record(linkedMapOf(417 to wire(9))))))
        val upload = call(170, WireValue.Record())
        assertSame(upload, Host.invoke(upload))

        val request = Networking.Request(id = 11, method = "POST", url = "https://discord.com/api/v9/science", headers = emptyList())
        request.respond(204)
        val event = HostFrame.parse(sent.single())!!
        assertEquals(EVENT, event.kind)
        assertEquals(52, event.method)
        assertEquals(mapOf(417 to wire(11), 430 to wire(204)), event.record().fields)
    }

    @Test
    fun `an event a handler sends follows the event it handles into Phoenix's queue`() {
        Host.onEvent(Http) { http -> if (http.id == 21) Host.send(Http(id = 22, status = 200)) }
        val event = HostFrame(EVENT, 0, 52, 0, WireValue.Record(linkedMapOf(417 to wire(21), 430 to wire(204))), ByteArray(0)).encode()

        assertSame(event, Host.deliver(event))
        assertEquals(emptyList(), sent)
        Host.delivered()
        assertEquals(22, HostFrame.parse(sent.single())!!.record().fields.getValue(417).int())
    }
}
