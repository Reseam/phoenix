// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.discord.MessageType
import app.reseam.discord.phoenix.gateway.Gateway
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

class MessagesTest {
    private var on = true

    private fun create(d: String) = """{"t":"MESSAGE_CREATE","s":1,"op":0,"d":$d}""".toByteArray()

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
}
