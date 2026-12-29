// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

import android.util.Log
import app.reseam.discord.phoenix.Gates
import app.reseam.discord.phoenix.WireValue
import app.reseam.discord.phoenix.WireWriter
import app.reseam.discord.phoenix.wire
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Java's views as Phoenix builds them. Edits go in as updates after Phoenix's own ops in a batch, so
 * Phoenix's bytes stay as they are. An edit applies again whenever Phoenix changes the view or a view
 * inside it, which Phoenix does when it reuses a view for something else, and a prop no edit sets any
 * more goes back to Phoenix's value. A copy is made again when Phoenix changes the view it was made for.
 */
object Views {
    private class Edit(val match: ViewMatch, val around: ViewMatch?, val enabled: () -> Boolean, val edit: View.() -> Unit)

    private class Scroll(val match: ViewMatch, val enabled: () -> Boolean, val edit: (View, WireValue) -> WireValue?)

    private class Insert(val anchor: ViewMatch, val enabled: () -> Boolean, val parent: (View) -> View, val build: (View) -> Copy?)

    private val edits = CopyOnWriteArrayList<Edit>()
    private val inserts = CopyOnWriteArrayList<Insert>()
    private val scrolls = CopyOnWriteArrayList<Scroll>()
    @Volatile private var renderer: ((ByteArray) -> Unit)? = null
    private val tree = ViewTree()
    private val input = ViewInput(tree)
    private val copies = ViewCopies(tree, input::handled)

    @Volatile private var stale = false

    // An edit that also reads the views beside it names the view [around] them, and runs again when anything in that changes.
    fun edit(match: ViewMatch, around: ViewMatch? = null, edit: View.() -> Unit) {
        edits += Edit(match, around, Gates.current(), edit)
    }

    // Edits each view of [component] knowing what it shows.
    fun edit(component: Component, edit: View.(key: String) -> Unit) = edit(component.match) { component.keyOf(this)?.let { edit(it) } }

    fun hide(match: ViewMatch) = edit(match) { hidden = true }

    // [edit] answers a scroll Phoenix asks of a view with one to follow it, or null to leave it.
    fun editScroll(match: ViewMatch, edit: (View, WireValue) -> WireValue?) {
        scrolls += Scroll(match, Gates.current(), edit)
    }

    /**
     * Keeps what [build] makes for each view [target] matches as that view's last child: Phoenix keeps
     * children it doesn't know past its own when it edits a list, but a copy among them would shift the
     * places its edits name. [build] returns null while there is nothing to show, and runs again on
     * [refresh], which makes every copy anew.
     */
    fun append(target: ViewMatch, build: (target: View) -> Copy?) {
        inserts += Insert(target, Gates.current(), { it }, build)
    }

    fun append(target: Component, build: (target: View, key: String) -> Copy?) = append(target.match) { view -> target.keyOf(view)?.let { build(view, it) } }

    // Keeps a copy of each view [source] matches as the last child of the source's parent.
    fun clone(source: ViewMatch, edit: CloneEdit.(source: View) -> Unit) {
        inserts += Insert(source, Gates.current(), { it.parent!! }) { source -> copy(source) { edit(source) } }
    }

    // A handler returns false to take the event, so Phoenix never sees it.
    fun on(match: ViewMatch, event: String, handler: (View, WireValue) -> Boolean) = input.on(match, event, Gates.current(), handler)

    fun on(component: Component, event: String, handler: (View, key: String, WireValue) -> Boolean) =
        on(component.match, event) { view, value -> component.keyOf(view)?.let { handler(view, it, value) } ?: true }

    @Synchronized
    fun send(view: View, event: String, value: WireValue = WireValue.Record()) = input.send(view, event, value)

    // Sends the event the way the user makes it, so a handler can take it before Phoenix sees it.
    @Synchronized
    fun emit(view: View, event: String, value: WireValue = WireValue.Record()) = input.emit(view, event, value)

    // Runs one of the view's accessibility actions, as a screen reader would.
    fun perform(view: View, action: String) = send(view, "accessibilityAction", record("name" to wire(action)))

    @Synchronized
    fun all(match: ViewMatch): List<View> = tree.nodes.values.map { View(tree, it) }.filter(match.matches)

    // [send] must not run the frame inside a render, which can call it.
    @Synchronized
    fun connect(send: (ByteArray) -> Unit) = input.connect(send)

    // [render] hands a batch to Java the way Phoenix does, outside any render.
    fun connectRenderer(render: (ByteArray) -> Unit) {
        renderer = render
    }

    // The events in [frame] that no handler takes, or null when none are left.
    @Synchronized
    fun dispatch(frame: ByteArray): ByteArray? = input.dispatch(frame)

    // For a new guest, which builds its views anew.
    @Synchronized
    fun reset() {
        tree.clear()
        copies.clear()
    }

    // For edits and appends whose outcome changed without Phoenix touching the view.
    fun refresh() {
        stale = true
        renderer?.invoke(emptyViewBatch())
    }

    @Synchronized
    fun render(batch: ByteArray, length: Int): ByteArray {
        val out = WireWriter().apply { raw(batch.copyOf(length)) }
        try {
            val ops = viewOps(batch, length)
            val touched = ops.flatMap(tree::apply)
            if (ViewOp.Root(NO_VIEW) in ops) copies.clear()
            val rebuild = stale.also { stale = false }
            val nodes = if (rebuild) tree.nodes.values.toList() else tree.withAncestors(touched)
            editScrolls(ops.filterIsInstance<ViewOp.ScrollTo>(), out)
            editProps(if (rebuild) nodes else nodes + beside(nodes), out)
            if (rebuild) copies.dropAll(out) else copies.drop(ops.mapNotNullTo(HashSet()) { (it as? ViewOp.Update)?.node }, out)
            insertCopies(nodes, out)
            copies.keep(out)
        } catch (e: Exception) {
            Log.w("Reseam", "phoenix views: cannot read a batch of $length bytes", e)
        }
        return out.bytes()
    }

    // The views whose edits read what changed in [changed] without being part of it.
    private fun beside(changed: List<Node>): Collection<Node> {
        val reaching = edits.filter { it.around != null && it.enabled() }
        if (reaching.isEmpty()) return emptyList()
        return changed.map { View(tree, it) }
            .flatMap { view -> reaching.filter { it.around!!.matches(view) }.flatMap { view.findAll(it.match) } }
            .mapTo(LinkedHashSet()) { it.node } - changed.toSet()
    }

    private fun editScrolls(scrollTos: List<ViewOp.ScrollTo>, out: WireWriter) = scrollTos.forEach { scroll ->
        val view = tree.nodes[scroll.node]?.let { View(tree, it) } ?: return@forEach
        scrolls.filter { it.enabled() && it.match.matches(view) }
            .forEach { isolated { it.edit(view, scroll.request) }?.let { request -> tree.emit(ViewOp.ScrollTo(scroll.node, request), out) } }
    }

    private fun editProps(nodes: List<Node>, out: WireWriter) = nodes.forEach { node ->
        val edit = ViewEdit()
        val view = View(tree, node, edit)
        edits.filter { it.enabled() && it.match.matches(view) }.forEach { isolated { it.edit(view) } }
        // A prop no edit sets any more goes back to Phoenix's value.
        val restored = node.replaced.filterKeys { it !in edit.props }.mapValues { it.value ?: WireValue.Null }
        restored.keys.forEach(node.replaced::remove)
        edit.props.keys.forEach { id -> if (id !in node.replaced) node.replaced[id] = node.props[id] }
        val changed = (restored + edit.props).filter { (id, value) -> node.props[id] != value }
        if (changed.isNotEmpty()) tree.emit(ViewOp.Update(node.id, changed), out)
    }

    private fun insertCopies(nodes: List<Node>, out: WireWriter) = nodes.forEach { node ->
        val view = View(tree, node)
        inserts.filter { !copies.made(it, node) && it.enabled() && it.anchor.matches(view) }.forEach { insert ->
            val copy = isolated { insert.build(view) } ?: return@forEach
            copies.insert(insert, node, insert.parent(view), copy, out)
        }
    }

    // A failing feature leaves the others' edits in the batch.
    private fun <T> isolated(run: () -> T): T? = try {
        run()
    } catch (e: Exception) {
        Log.w("Reseam", "phoenix views: a view edit failed", e)
        null
    }
}
