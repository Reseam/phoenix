// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix

import app.reseam.discord.phoenix.ui.ChildEdit
import app.reseam.discord.phoenix.ui.EventBatch
import app.reseam.discord.phoenix.ui.accessibilityId
import app.reseam.discord.phoenix.ui.ViewEvent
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
import kotlin.test.assertEquals

class ViewExitsTest {
    @BeforeTest
    fun reset() = Views.reset()

    @Test
    fun `an edit goes in after a batch that revives views or hands rows on`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden"))
        Views.hide(view { accessibilityId("tray.gift") })
        val ops = batch(ViewOp.Revive(70)) + byteArrayOf(12, 70, 0, 0, 0, 2, 0, 0, 0, 71, 0, 0, 0, 72, 0, 0, 0) +
            WireWriter().apply { op(ViewOp.Create(73, "view", mapOf(0 to wire("tray.gift")))) }.bytes()
        assertEquals(mapOf(1 to wire(true)), viewOps(Views.render(ops, ops.size)).updates(73))
    }

    @Test
    fun `a revive takes back the views its delete dropped until their exit ends`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden", "text", "exitRevive", "exitEnd"))
        Views.connect { }
        val toast = view { accessibilityId("toast") }
        render(ViewOp.Create(80, "view", mapOf(0 to wire("toast"), 3 to wire(true))), ViewOp.Create(81, "text", mapOf(2 to wire("Sent"))), ViewOp.Children(80, listOf(81)))

        render(ViewOp.Delete(listOf(80, 81)))
        assertEquals(emptyList(), Views.all(toast))
        render(ViewOp.Revive(80))
        assertEquals(listOf("Sent"), Views.all(toast).single().children.map { it.text })
        // Java forgot the children with the delete, so an edit of them starts from none.
        render(ViewOp.ChildEdits(80, listOf(ChildEdit(0, 0, listOf(81)))))
        assertEquals(listOf(81), Views.all(toast).single().children.map { it.id })

        render(ViewOp.Delete(listOf(80, 81)))
        Views.dispatch(EventBatch(listOf(ViewEvent(80, 4, WireValue.Record()).encode())).encode())
        render(ViewOp.Revive(80))
        assertEquals(emptyList(), Views.all(toast))
    }

    @Test
    fun `a root of no view drops every view and copy, so views built anew get theirs`() {
        Phoenix.install(positional(1 to "@http"), arrayOf("accessibilityId", "hidden", "text", "on"))
        var note = "old"
        Views.append(view { accessibilityId("rebuilt") }) { copy(it) { edit(it) { text = note } } }
        val rebuilt = ViewOp.Create(90, "text", mapOf(0 to wire("rebuilt")))
        render(rebuilt, ViewOp.Create(91, "text", mapOf(0 to wire("left behind"))))

        note = "new"
        val after = render(ViewOp.Root(0), rebuilt)
        assertEquals(listOf(wire("new")), after.filterIsInstance<ViewOp.Create>().mapNotNull { it.props[2] })
        assertEquals(emptyList(), after.filterIsInstance<ViewOp.Delete>())
        assertEquals(emptyList(), Views.all(view { accessibilityId("left behind") }))
    }
}
