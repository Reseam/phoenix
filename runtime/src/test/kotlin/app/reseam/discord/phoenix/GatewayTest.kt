// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.gateway.Gateway
import app.reseam.discord.phoenix.gateway.MessageCreate
import app.reseam.discord.phoenix.gateway.TypingStart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import org.json.JSONObject

class GatewayTest {
    private fun dispatch(event: String, d: String) = """{"t":"$event","s":3,"op":0,"d":$d}""".toByteArray()

    @Test
    fun `a handler edits an event through its typed view`() {
        Gateway.on(MessageCreate) { message ->
            message.content = "${message.author.username}: ${message.content}"
            true
        }
        val out = Gateway.inbound("text", dispatch("MESSAGE_CREATE", """{"id":"1","content":"hi","author":{"id":"2","username":"stellar"},"extra":true}"""), true)!!

        val d = JSONObject(String(out)).getJSONObject("d")
        assertEquals("stellar: hi", d.getString("content"))
        assertEquals(true, d.getBoolean("extra"))
    }

    @Test
    fun `a handler drops an event and others pass unparsed`() {
        Gateway.on(TypingStart) { false }
        assertNull(Gateway.inbound("text", dispatch("TYPING_START", """{"channel_id":"5"}"""), true))

        val other = dispatch("PRESENCE_UPDATE", "{}")
        assertSame(other, Gateway.inbound("text", other, true))
    }
}
