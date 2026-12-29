// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.ui.accessibilityId
import app.reseam.discord.phoenix.ui.ViewOp
import app.reseam.discord.phoenix.ui.Views
import app.reseam.discord.phoenix.ui.copy
import app.reseam.discord.phoenix.ui.hidden
import app.reseam.discord.phoenix.ui.on
import app.reseam.discord.phoenix.ui.op
import app.reseam.discord.phoenix.ui.text
import app.reseam.discord.phoenix.ui.view
import app.reseam.discord.phoenix.ui.viewOps
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ViewCopiesTest {
    @BeforeTest
    fun reset() = Views.reset()

    @Test
    fun `an append builds copies without Discord's ids or unhandled events once its data is ready`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden", "text", "on"))
        Views.on(view { text("Owner") }, "press") { _, _ -> false }
        val rendered = mutableListOf<ByteArray>()
        Views.connectRenderer { rendered += Views.render(it, it.size) }
        var details: List<String>? = null
        Views.append(view { accessibilityId("sheet") }) { sheet ->
            val row = sheet.find(view { accessibilityId("row") })!!
            details?.let { values -> copy(row, values.map { value -> copy(row.children.single()) { edit(row.children.single()) { text = value } } }) }
        }
        val ops = WireWriter().apply {
            u8(1)
            op(ViewOp.Create(30, "view", mapOf(0 to wire("sheet"))))
            op(ViewOp.Create(31, "view", mapOf(0 to wire("row"), 3 to wire(listOf("press"), ::wire))))
            op(ViewOp.Create(32, "text", mapOf(2 to wire("Leave"))))
            op(ViewOp.Children(31, listOf(32)))
            op(ViewOp.Children(30, listOf(31)))
        }.bytes()
        assertContentEquals(ops, Views.render(ops, ops.size))

        details = listOf("Owner", "Created")
        Views.refresh()
        val added = viewOps(rendered.single(), rendered.single().size)
        assertEquals(listOf("Owner", "Created"), added.filterIsInstance<ViewOp.Create>().filter { it.kind == "text" }.map { it.props[2]!!.string() })
        assertEquals(listOf(30), added.filterIsInstance<ViewOp.Children>().map { it.parent }.takeLast(1))
        assertEquals(emptySet(), added.filterIsInstance<ViewOp.Create>().flatMap { it.props.keys }.toSet() intersect setOf(0, 3))
        assertEquals(listOf("press"), added.filterIsInstance<ViewOp.Update>().single { 3 in it.props }.props[3]!!.list { it.string() })
    }

    @Test
    fun `an append is made again for what its view shows once Phoenix reuses the view`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden", "text", "on"))
        val notes = mapOf("1" to "edited once")
        Views.append(view { accessibilityIdStartingWith("note:") }) { content -> notes[content.accessibilityId!!.removePrefix("note:")]?.let { note -> copy(content) { edit(content) { text = note } } } }
        val ops = WireWriter().apply {
            u8(1)
            op(ViewOp.Create(60, "view", emptyMap()))
            op(ViewOp.Create(61, "text", mapOf(0 to wire("note:1"), 2 to wire("Hi"))))
            op(ViewOp.Children(60, listOf(61)))
        }.bytes()
        val made = viewOps(Views.render(ops, ops.size)).filterIsInstance<ViewOp.Create>().single { it.props[2] == wire("edited once") }

        val reused = WireWriter().apply { u8(1); op(ViewOp.Update(61, mapOf(0 to wire("note:2"), 2 to wire("Hello")))) }.bytes()
        val after = viewOps(Views.render(reused, reused.size))
        assertEquals(listOf(made.node), after.filterIsInstance<ViewOp.Delete>().flatMap { it.nodes })
        assertEquals(emptyList(), after.filterIsInstance<ViewOp.Create>())
    }

    @Test
    fun `a copy made again takes the old one's place among its parent's children`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden", "text", "on"))
        Views.append(view { accessibilityId("counter") }) { copy(it) { edit(it) { text = "copy" } } }
        render(ViewOp.Create(95, "text", mapOf(0 to wire("counter"))))
        val after = render(ViewOp.Update(95, mapOf(2 to wire("1"))))
        assertEquals(1, after.filterIsInstance<ViewOp.Children>().single { it.parent == 95 }.children.size)
    }
}
