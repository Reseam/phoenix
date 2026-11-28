// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.host.Host
import app.reseam.discord.phoenix.host.Networking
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

    private val table = arrayOf(
        "Networking 2", "Networking.request 168", "Networking.cancel 169", "Networking.upload 170", "@http 52",
        "id 417", "method 421", "url 422", "headers 423", "responseHeaders 424", "redirects 425", "access 426",
        "status 430", "error 431", "fileError 432", "failure 433", "unknown 999",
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
}
