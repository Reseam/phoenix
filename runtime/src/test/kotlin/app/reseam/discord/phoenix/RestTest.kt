// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.host.Host
import app.reseam.discord.phoenix.host.Networking
import app.reseam.discord.phoenix.rest.AcknowledgeMessage
import app.reseam.discord.phoenix.rest.DeleteMessage
import app.reseam.discord.phoenix.rest.GetCurrentUser
import app.reseam.discord.phoenix.rest.GetGuild
import app.reseam.discord.phoenix.rest.GetUser
import app.reseam.discord.phoenix.rest.ListMessages
import app.reseam.discord.phoenix.rest.ModifyUserSettingsProto
import app.reseam.discord.phoenix.rest.Rest
import app.reseam.discord.phoenix.rest.TriggerTypingIndicator
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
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
    private val called = LinkedBlockingQueue<ByteArray>()

    @BeforeTest
    fun install() {
        Phoenix.install(
            positional(
                2 to "Networking", 168 to "Networking.request", 52 to "@http", 417 to "id", 421 to "method", 422 to "url", 423 to "headers", 424 to "responseHeaders",
                425 to "redirects", 426 to "access", 430 to "status", 431 to "error", 432 to "fileError", 433 to "failure", 1280 to "setCookies", 2118 to "progress",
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

    private fun ownRequest(): Networking.Request {
        val call = HostFrame.parse(called.poll(5, TimeUnit.SECONDS)!!)!!
        assertEquals(2 to 168, call.module to call.method)
        return Networking.Request(call.record(), call.body)
    }

    private fun answer(request: Networking.Request, status: Int, body: String = "") =
        Host.deliver(HostFrame(EVENT, 0, 52, 0, WireValue.Record(linkedMapOf(417 to wire(request.id), 430 to wire(status))), body.toByteArray()).encode())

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
        Host.delivered()
        assertEquals(1, delivered.length())
        assertEquals("HI", delivered.getJSONObject(0).getString("content"))

        val unrelated = HostFrame(EVENT, 0, 52, 0, WireValue.Record(linkedMapOf(417 to wire(6), 430 to wire(200))), "[]".toByteArray()).encode()
        assertSame(unrelated, Host.deliver(unrelated))
        Host.delivered()
    }

    @Test
    fun `a response handler reads the request it answers`() {
        val asked = mutableListOf<String>()
        Rest.onResponse(ListMessages) { request, _ -> if (request.channelId == "8") asked += "${request.after} ${request.limit}" }
        assertNotNull(Host.invoke(request("GET", "https://discord.com/api/v9/channels/8/messages?limit=25&after=3")))

        Host.deliver(HostFrame(EVENT, 0, 52, 0, WireValue.Record(linkedMapOf(417 to wire(5), 430 to wire(200))), "[]".toByteArray()).encode())
        Host.delivered()
        assertEquals(listOf("3 25"), asked)
    }

    @Test
    fun `a request of our own goes out like Discord's and its response never reaches Phoenix`() {
        val auth = listOf("Authorization" to "token")
        Host.invoke(request("GET", "https://discord.com/api/v9/users/@me", headers = auth))

        val guild = Rest.get(GetGuild, "42", query = mapOf("with_counts" to "true"))

        val own = ownRequest()
        assertEquals("https://discord.com/api/v9/guilds/42?with_counts=true", own.url)
        assertEquals(auth, own.headers)

        assertNull(answer(own, 200, """{"owner_id":"7"}"""))
        assertEquals("7", guild.get().body.ownerId)
    }

    @Test
    fun `a request of our own that Discord refuses for now is sent again`() {
        Host.invoke(request("GET", "https://discord.com/api/v9/users/@me"))
        val guild = Rest.get(GetGuild, "42")

        val refused = ownRequest()
        answer(refused, 429, """{"message":"You are being rate limited.","retry_after":0.05,"global":false}""")
        val again = ownRequest()
        assertEquals(refused.url, again.url)
        answer(again, 200, """{"owner_id":"7"}""")

        assertEquals("7", guild.get().body.ownerId)
    }

    @Test
    fun `a request of our own without a body completes on an empty response`() {
        Host.invoke(request("GET", "https://discord.com/api/v9/users/@me", headers = listOf("Authorization" to "token", "Content-Type" to "application/json")))

        val deleted = Rest.send(DeleteMessage, "7", "9")

        val own = ownRequest()
        assertEquals("DELETE" to "https://discord.com/api/v9/channels/7/messages/9", own.method to own.url)
        assertEquals(listOf("Authorization" to "token"), own.headers)
        assertNull(answer(own, 204))
        assertEquals(204, deleted.get().status)
    }

    @Test
    fun `a request of our own with a body carries it as JSON`() {
        Host.invoke(request("GET", "https://discord.com/api/v9/users/@me", headers = listOf("Authorization" to "token", "Content-Type" to "text/plain")))

        val settings = Rest.send(ModifyUserSettingsProto, ModifyUserSettingsProto.Body().apply { settings = "CgA=" }, "2")

        val own = ownRequest()
        assertEquals("PATCH" to "https://discord.com/api/v9/users/@me/settings-proto/2", own.method to own.url)
        assertEquals(listOf("Authorization" to "token", "Content-Type" to "application/json"), own.headers)
        assertEquals("""{"settings":"CgA="}""", String(own.payload))

        assertNull(answer(own, 200, """{"settings":"CgA="}"""))
        assertEquals("CgA=", settings.get().body.settings)
    }
}
