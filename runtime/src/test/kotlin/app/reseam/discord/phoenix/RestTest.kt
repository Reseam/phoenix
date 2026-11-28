// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.host.Host
import app.reseam.discord.phoenix.host.Networking
import app.reseam.discord.phoenix.rest.AcknowledgeMessage
import app.reseam.discord.phoenix.rest.GetCurrentUser
import app.reseam.discord.phoenix.rest.GetGuild
import app.reseam.discord.phoenix.rest.GetUser
import app.reseam.discord.phoenix.rest.ListMessages
import app.reseam.discord.phoenix.rest.Rest
import app.reseam.discord.phoenix.rest.TriggerTypingIndicator
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import org.json.JSONArray
import org.json.JSONObject

class RestTest {
    private val sent = mutableListOf<ByteArray>()
    private val called = mutableListOf<ByteArray>()

    @BeforeTest
    fun install() {
        Phoenix.install(
            arrayOf(
                "Networking 2", "Networking.request 168", "@http 52", "id 417", "method 421", "url 422", "headers 423", "responseHeaders 424",
                "redirects 425", "access 426", "status 430", "error 431", "fileError 432", "failure 433",
            ),
            emptyArray(),
        )
        Phoenix.connect(enqueue = { sent += it }, call = { called += it })
    }

    private fun request(method: String, url: String, body: String = "", headers: List<Pair<String, String>> = emptyList()) = HostFrame(
        CALL, 2, 168, 7,
        WireValue.Record(linkedMapOf(417 to wire(5), 421 to wire(method), 422 to wire(url), 423 to wire(headers) { wire(it, ::wire, ::wire) })),
        body.toByteArray(),
    ).encode()

    @Test
    fun `a handler reads path parameters and edits the JSON body`() {
        Rest.on(AcknowledgeMessage) { ack ->
            assertEquals("123" to "456", ack.channelId to ack.messageId)
            ack.body.manual = false
            true
        }
        val frame = request("POST", "https://discord.com/api/v9/channels/123/messages/456/ack", """{"token":"t","manual":true}""")
        val body = JSONObject(String(HostFrame.parse(Host.invoke(frame)!!)!!.body))
        assertEquals(false, body.getBoolean("manual"))
        assertEquals("t", body.getString("token"))
    }

    @Test
    fun `a handler answers a request locally`() {
        Rest.on(TriggerTypingIndicator) { typing ->
            typing.respond(204)
            false
        }
        assertNull(Host.invoke(request("POST", "https://discord.com/api/v9/channels/9/typing")))
        assertEquals(mapOf(417 to wire(5), 430 to wire(204)), HostFrame.parse(sent.single())!!.record().fields)
    }

    @Test
    fun `a request goes to its most specific documented route`() {
        Rest.on(GetUser) { error("GET /users/@me is GetCurrentUser") }
        val me = request("GET", "https://discord.com/api/v9/users/@me")
        assertSame(me, Host.invoke(me))

        Rest.on(GetCurrentUser) { it.respond { id = "1" }; false }
        assertNull(Host.invoke(request("GET", "https://discord.com/api/v9/users/@me")))
        assertEquals("""{"id":"1"}""", String(HostFrame.parse(sent.last())!!.body))
    }

    @Test
    fun `a response handler edits what Phoenix receives, typed by the route`() {
        Rest.onResponse(ListMessages) { response ->
            assertEquals(200, response.status)
            response.body.removeAll { it.id == "2" }
            response.body.forEach { it.content = it.content.uppercase() }
        }
        assertNotNull(Host.invoke(request("GET", "https://discord.com/api/v9/channels/7/messages?limit=50")))

        val reply = HostFrame(EVENT, 0, 52, 0, WireValue.Record(linkedMapOf(417 to wire(5), 430 to wire(200))), """[{"id":"1","content":"hi"},{"id":"2","content":"blocked"}]""".toByteArray())
        val delivered = JSONArray(String(HostFrame.parse(Host.deliver(reply.encode())!!)!!.body))
        assertEquals(1, delivered.length())
        assertEquals("HI", delivered.getJSONObject(0).getString("content"))

        val unrelated = HostFrame(EVENT, 0, 52, 0, WireValue.Record(linkedMapOf(417 to wire(6), 430 to wire(200))), "[]".toByteArray()).encode()
        assertSame(unrelated, Host.deliver(unrelated))
    }

    @Test
    fun `a request of our own goes out like Discord's and its response never reaches Phoenix`() {
        val auth = listOf("Authorization" to "token")
        Host.invoke(request("GET", "https://discord.com/api/v9/users/@me", headers = auth))

        val guild = Rest.get(GetGuild, "42", query = mapOf("with_counts" to "true"))

        val call = HostFrame.parse(called.single())!!
        assertEquals(2 to 168, call.module to call.method)
        val own = Networking.Request(call.record(), call.body)
        assertEquals("https://discord.com/api/v9/guilds/42?with_counts=true", own.url)
        assertEquals(auth, own.headers)

        val reply = HostFrame(EVENT, 0, 52, 0, WireValue.Record(linkedMapOf(417 to wire(own.id), 430 to wire(200))), """{"owner_id":"7"}""".toByteArray())
        assertNull(Host.deliver(reply.encode()))
        assertEquals("7", guild.get().body.ownerId)
    }
}
