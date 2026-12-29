// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.discord.MessageType
import app.reseam.discord.phoenix.gateway.Gateway
import app.reseam.discord.phoenix.host.Host
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

class MessagesTest {
    private var on = true

    private fun create(d: String) = """{"t":"MESSAGE_CREATE","s":1,"op":0,"d":$d}""".toByteArray()

    private fun update(d: String) = """{"t":"MESSAGE_UPDATE","s":1,"op":0,"d":$d}""".toByteArray()

    @Test
    fun `gated features act only while their gate is on`() {
        Phoenix.gated({ on }) {
            Messages.hide { it.author.id == "9" }
            Messages.edit { message ->
                message.reactions = null
                if (message.type == MessageType.REPLY) message.type = MessageType.DEFAULT
            }
        }
        val blocked = create("""{"id":"1","type":0,"content":"x","author":{"id":"9","username":"b"}}""")
        assertNull(Gateway.inbound("text", blocked, true))

        val reply = create("""{"id":"2","type":19,"content":"x","author":{"id":"1","username":"a"},"reactions":[{"count":1}]}""")
        val shown = JSONObject(String(Gateway.inbound("text", reply, true)!!)).getJSONObject("d")
        assertFalse(shown.has("reactions"))
        assertTrue(shown.getLong("type") == 0L)

        on = false
        assertNotNull(Gateway.inbound("text", blocked, true))
    }

    @Test
    fun `receivers see a message before it is edited or hidden`() {
        val contents = mutableListOf<String>()
        Messages.edit { if (it.id == "3") it.content = "edited" }
        Messages.hide { it.id == "4" }
        Messages.onReceived { contents += it.content }

        val edited = update("""{"id":"3","content":"sent"}""")
        val shown = JSONObject(String(Gateway.inbound("text", edited, true)!!)).getJSONObject("d")
        assertEquals("edited", shown.getString("content"))

        assertNull(Gateway.inbound("text", update("""{"id":"4","content":"hidden"}"""), true))
        assertEquals(listOf("sent", "hidden"), contents)
    }

    private fun saved(vararg rows: Pair<String, String>) = WireWriter().apply {
        rows.forEach { (key, value) -> listOf(key, value).forEach { text -> text.toByteArray().let { i32(it.size); raw(it) } } }
    }.bytes()

    private fun frame(kind: Int, method: Int, args: WireValue.Record, body: ByteArray = ByteArray(0)) = HostFrame(kind, 2, method, 7, args, body).encode()

    @Test
    fun `saved messages are read from what Phoenix loads of its messages table`() {
        Phoenix.install(
            positional(1 to "Database.scan", 2 to "Database", 3 to "Database.scanAsync", 4 to "@scanned", 5 to "Database.get", 10 to "table", 11 to "keysOnly", 12 to "id", 13 to "count"),
            emptyArray(),
        )
        val ids = mutableListOf<String>()
        Messages.onSaved { ids += "${it.channelId}/${it.id}" }
        fun args(table: String, vararg more: Pair<Int, WireValue>) = WireValue.Record(linkedMapOf(10 to wire(table), 11 to wire(false), *more))
        fun reply(method: Int, body: ByteArray) = frame(REPLY, method, WireValue.Record(linkedMapOf(13 to wire(1))), body)

        val rows = reply(1, saved("a" to """{"id":"1","channel_id":"8"}""", "b" to """{"id":"2"}""", "c" to """{"id":"3","channel_id":"8"}"""))
        assertContentEquals(rows, Host.reply(frame(CALL, 1, args("messages")), rows))
        Host.reply(frame(CALL, 1, args("users")), reply(1, saved("a" to """{"id":"4","channel_id":"8"}""")))
        Host.reply(frame(CALL, 5, args("messages")), reply(5, """{"id":"5","channel_id":"8"}""".toByteArray()))
        assertEquals(listOf("8/1", "8/3", "8/5"), ids)

        Host.invoke(frame(CALL, 3, args("messages", 12 to wire(21))))
        Host.invoke(frame(CALL, 3, args("users", 12 to wire(22))))
        listOf(21 to "6", 22 to "7").forEach { (scan, id) ->
            Host.deliver(frame(EVENT, 4, WireValue.Record(linkedMapOf(12 to wire(scan))), saved("a" to """{"id":"$id","channel_id":"8"}""")))
            Host.delivered()
        }
        assertEquals("8/6", ids.last())
    }
}
