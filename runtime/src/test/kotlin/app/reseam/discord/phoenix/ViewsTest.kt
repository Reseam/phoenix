// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.ui.EventBatch
import app.reseam.discord.phoenix.ui.accessibilityId
import app.reseam.discord.phoenix.ui.ViewEvent
import app.reseam.discord.phoenix.ui.ViewOp
import app.reseam.discord.phoenix.ui.Views
import app.reseam.discord.phoenix.ui.copy
import app.reseam.discord.phoenix.ui.field
import app.reseam.discord.phoenix.ui.hidden
import app.reseam.discord.phoenix.ui.on
import app.reseam.discord.phoenix.ui.op
import app.reseam.discord.phoenix.ui.record
import app.reseam.discord.phoenix.ui.text
import app.reseam.discord.phoenix.ui.view
import app.reseam.discord.phoenix.ui.viewOps
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ViewsTest {
    private var on = true

    private fun createButton(node: Int, id: String) = WireWriter().apply {
        u8(1)
        u8(1)
        i32(node)
        "view".toByteArray().let { u16(it.size); raw(it) }
        u16(1)
        u16(0)
        value(wire(id))
    }.bytes()

    @Test
    fun `an edit goes in after Phoenix's ops while its gate is on`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden"))
        Phoenix.gated({ on }) { Views.hide(view { accessibilityId("composer.gift") }) }

        val gift = createButton(7, "composer.gift")
        val rendered = Views.render(gift + ByteArray(4), gift.size)
        val hidden = WireWriter().apply { u8(2); i32(7); u16(1); u16(1); value(wire(true)) }.bytes()
        assertContentEquals(gift + hidden, rendered)

        val send = createButton(8, "send")
        assertContentEquals(send, Views.render(send, send.size))

        on = false
        val again = createButton(9, "composer.gift")
        assertEquals(again.size, Views.render(again, again.size).size)
    }

    @Test
    fun `an action is performed on each view in the rail that offers it`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden", "accessibilityActions", "name", "accessibilityAction"))
        val actions = wire(listOf("mark-as-read", "notifications")) { record("name" to wire(it)) }
        val ops = WireWriter().apply {
            u8(1)
            op(ViewOp.Create(20, "list", emptyMap()))
            op(ViewOp.Create(21, "view", mapOf(0 to wire("navigation.server:1"), 2 to actions)))
            op(ViewOp.Create(22, "view", mapOf(2 to actions)))
            op(ViewOp.Create(23, "view", mapOf(2 to actions)))
            op(ViewOp.Children(20, listOf(21, 22)))
        }.bytes()
        Views.render(ops, ops.size)
        val sent = mutableListOf<ByteArray>()
        Views.connect { sent += it }

        val rail = view { kind("list"); contains(view { accessibilityIdStartingWith("navigation.server:") }) }
        Views.all(view { within(rail); offers("mark-as-read") }).forEach { Views.perform(it, "mark-as-read") }

        val events = sent.map { ViewEvent.parse(EventBatch.parse(it)!!.elements.single())!! }
        assertEquals(listOf(21, 22), events.map { it.node })
        assertEquals(listOf("mark-as-read", "mark-as-read"), events.map { it.value.field("name")!!.string() })
    }

    @Test
    fun `an emitted event reaches Phoenix only when no handler takes it`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden", "text", "press"))
        val ops = WireWriter().apply {
            u8(1)
            op(ViewOp.Create(30, "view", mapOf(0 to wire("alert-action:yes"))))
            op(ViewOp.Create(31, "view", mapOf(0 to wire("alert-action:no"))))
        }.bytes()
        Views.render(ops, ops.size)
        Views.on(view { accessibilityId("alert-action:yes") }, "press") { _, _ -> false }
        val sent = mutableListOf<ByteArray>()
        Views.connect { sent += it }

        Views.all(view { accessibilityIdStartingWith("alert-action:") }).sortedBy { it.id }.forEach { Views.emit(it, "press") }

        assertEquals(listOf(31), sent.map { ViewEvent.parse(EventBatch.parse(it)!!.elements.single())!!.node })
    }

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
    fun `a prop goes back to Phoenix's value once the view stops matching, even through a view inside it`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden", "text"))
        Views.edit(view { accessibilityId("row-body"); contains(view { text("deleted") }) }) { hidden = true }
        val ops = WireWriter().apply {
            u8(1)
            op(ViewOp.Create(40, "view", mapOf(0 to wire("row-body"), 1 to wire(false))))
            op(ViewOp.Create(41, "text", mapOf(2 to wire("deleted"))))
            op(ViewOp.Children(40, listOf(41)))
        }.bytes()
        assertEquals(mapOf(1 to wire(true)), viewOps(Views.render(ops, ops.size)).updates(40))

        val reused = WireWriter().apply { u8(1); op(ViewOp.Update(41, mapOf(2 to wire("kept")))) }.bytes()
        assertEquals(mapOf(1 to wire(false)), viewOps(Views.render(reused, reused.size)).updates(40))
    }

    @Test
    fun `an edit reads Phoenix's value of a prop it changes, so it stays in place`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden", "text", "on"))
        Views.edit(view { accessibilityId("send-button") }) { if ("longPress" !in on.orEmpty()) on = on.orEmpty() + "longPress" }
        val ops = WireWriter().apply { u8(1); op(ViewOp.Create(50, "view", mapOf(0 to wire("send-button"), 3 to wire(listOf("press"), ::wire)))) }.bytes()
        assertEquals(listOf("press", "longPress"), viewOps(Views.render(ops, ops.size)).updates(50)[3]!!.list { it.string() })

        val touched = WireWriter().apply { u8(1); op(ViewOp.Update(50, mapOf(2 to wire("Send")))) }.bytes()
        assertContentEquals(touched, Views.render(touched, touched.size))

        val events = WireWriter().apply { u8(1); op(ViewOp.Update(50, mapOf(3 to wire(listOf("press", "accessibilityTap"), ::wire)))) }.bytes()
        assertEquals(listOf("press", "accessibilityTap", "longPress"), viewOps(Views.render(events, events.size)).updates(50)[3]!!.list { it.string() })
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

    private fun viewOps(batch: ByteArray) = viewOps(batch, batch.size)

    private fun List<ViewOp>.updates(node: Int) = filterIsInstance<ViewOp.Update>().filter { it.node == node }.last().props
}
