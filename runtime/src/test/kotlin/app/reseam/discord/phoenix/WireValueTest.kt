// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import kotlin.test.Test
import kotlin.test.assertEquals

class WireValueTest {
    @Test
    fun `every kind of value reads back as written, with what follows it in place`() {
        val values = listOf(
            WireValue.Null,
            wire(true),
            wire(7),
            wire(1L shl 40),
            wire(0.5),
            wire("text"),
            wire(listOf("a", "b"), ::wire),
            WireValue.Record(linkedMapOf(3 to wire(1), 1 to wire("x"))),
            wire(mapOf("reducedMotion" to true, "fill" to false), ::wire),
            WireValue.Words(intArrayOf(1, 2, 3)),
            WireValue.Rect(0f, -12.5f, 8f, 16f),
        )
        val reader = WireReader(WireWriter().apply { values.forEach { value(it); value(wire("after")) } }.bytes())
        values.forEach { assertEquals(listOf(it, wire("after")), listOf(reader.value(), reader.value())) }
    }
}
