// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.ui

class ViewMatch internal constructor(internal val matches: (View) -> Boolean)

class ViewQuery internal constructor() {
    internal val tests = mutableListOf<(View) -> Boolean>()

    fun kind(kind: String) {
        tests += { it.kind == kind }
    }

    fun accessibilityId(id: String) {
        tests += { it.accessibilityId == id }
    }

    fun accessibilityIdStartingWith(prefix: String) {
        tests += { it.accessibilityId?.startsWith(prefix) == true }
    }

    fun text(text: String) {
        tests += { it.text == text }
    }

    // A typed prop of the view, such as `has(View::role, "switch")`.
    fun <T> has(prop: (View) -> T?, value: T) {
        tests += { prop(it) == value }
    }

    fun child(match: ViewMatch) {
        tests += { it.children.any(match.matches) }
    }

    fun matching(match: ViewMatch) {
        tests += match.matches
    }

    fun on(event: String) {
        tests += { event in it.on.orEmpty() }
    }

    fun follows(match: ViewMatch) {
        tests += { it.previous?.let(match.matches) == true }
    }

    fun precedes(match: ViewMatch) {
        tests += { it.next?.let(match.matches) == true }
    }

    fun childCount(count: Int) {
        tests += { it.children.size == count }
    }

    // The view is its parent's only child.
    fun only() {
        tests += { it.parent?.children?.size == 1 }
    }

    fun lacks(match: ViewMatch) {
        tests += { it.find(match) == null }
    }

    fun first() {
        tests += { it.parent != null && it.previous == null }
    }

    fun last() {
        tests += { it.parent != null && it.next == null }
    }

    fun contains(match: ViewMatch) {
        tests += { it.find(match) != null }
    }

    fun within(match: ViewMatch) {
        tests += { it.ancestors.any(match.matches) }
    }

    fun offers(action: String) {
        tests += { view -> view.accessibilityActions.orEmpty().any { it.name == action } }
    }
}

fun view(block: ViewQuery.() -> Unit) = ViewQuery().apply(block).tests.let { tests -> ViewMatch { view -> tests.all { it(view) } } }

/** A kind of view Discord draws for something it shows, and the key of what each one shows. */
interface Component {
    val match: ViewMatch

    fun keyOf(view: View): String?

    // Views [match] accepts inside this component, keyed by the component they are in.
    fun part(match: ViewMatch): Component = Part(this, view { matching(match); within(this@Component.match) }) { true }

    // The first view [match] accepts inside this component, such as a row's title.
    fun firstPart(match: ViewMatch): Component =
        Part(this, view { matching(match); within(this@Component.match) }) { view -> container(view)?.find(match)?.id == view.id }

    // This component's views [match] also accepts, such as locked emoji.
    fun where(match: ViewMatch): Component = Part(this, view { matching(this@Component.match); matching(match) }) { true }

    // Views holding a view of this component as a child, such as the row around a message's author.
    fun holder(): Component = Holder(this)

    // The view of this component that holds [view], or [view] itself.
    fun container(view: View): View? = (sequenceOf(view) + view.ancestors).firstOrNull(this.match.matches)
}

private class Part(private val owner: Component, inside: ViewMatch, accepts: (View) -> Boolean) : Component {
    override val match = ViewMatch { inside.matches(it) && accepts(it) }

    override fun keyOf(view: View) = owner.container(view)?.let(owner::keyOf)
}

private class Holder(private val held: Component) : Component {
    override val match = view { child(held.match) }

    override fun keyOf(view: View) = view.children.firstNotNullOfOrNull(held::keyOf)
}

/** Views whose accessibility id is [prefix] and a key, as Discord ids rows by what they show: `message.content:<message id>`. */
class KeyedIds(private val prefix: String) : Component {
    override val match = view { accessibilityIdStartingWith(prefix) }

    fun id(key: String) = prefix + key

    override fun keyOf(view: View): String? = view.accessibilityId?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)

    // The key of the nearest view, [view] itself or one around it, that has such an id.
    fun keyAround(view: View): String? = container(view)?.let(::keyOf)
}
