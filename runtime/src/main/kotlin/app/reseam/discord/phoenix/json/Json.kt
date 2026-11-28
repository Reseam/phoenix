// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.json

import org.json.JSONArray
import org.json.JSONObject

interface DiscordObject {
    val json: JSONObject
}

class RawObject(override val json: JSONObject) : DiscordObject

internal fun JSONObject.stringOrNull(name: String): String? = if (isNull(name)) null else getString(name)

internal fun JSONObject.intOrNull(name: String): Int? = if (isNull(name)) null else getInt(name)

internal fun JSONObject.longOrNull(name: String): Long? = if (isNull(name)) null else getLong(name)

internal fun JSONObject.doubleOrNull(name: String): Double? = if (isNull(name)) null else getDouble(name)

internal fun JSONObject.booleanOrNull(name: String): Boolean? = if (isNull(name)) null else getBoolean(name)

internal fun <T> JSONObject.valueOrNull(name: String, convert: (Any) -> T): T? = if (isNull(name)) null else convert(get(name))

internal fun <T> JSONObject.list(name: String, convert: (Any) -> T): MutableList<T> = jsonList(getJSONArray(name), convert)

internal fun <T> JSONObject.listOrNull(name: String, convert: (Any) -> T): MutableList<T>? =
    if (isNull(name)) null else jsonList(getJSONArray(name), convert)

internal fun <T> JSONObject.map(name: String, convert: (Any) -> T): Map<String, T> = jsonMap(getJSONObject(name), convert)

internal fun <T> JSONObject.mapOrNull(name: String, convert: (Any) -> T): Map<String, T>? =
    if (isNull(name)) null else jsonMap(getJSONObject(name), convert)

internal fun <T> jsonList(array: JSONArray, convert: (Any) -> T): MutableList<T> = JsonList(array, convert)

internal fun JSONObject.write(name: String, value: Any?, optional: Boolean) {
    when {
        value != null -> put(name, value)
        optional -> remove(name)
        else -> put(name, JSONObject.NULL)
    }
}

internal fun <T> jsonArray(items: List<T>, convert: (T) -> Any?): JSONArray = JSONArray().apply { items.forEach { put(convert(it)) } }

internal fun <T> jsonObject(entries: Map<String, T>, convert: (T) -> Any?): JSONObject =
    JSONObject().apply { entries.forEach { (key, value) -> put(key, convert(value)) } }

internal fun <T> jsonMap(json: JSONObject, convert: (Any) -> T): Map<String, T> =
    json.keys().asSequence().associateWith { convert(json.get(it)) }

// Converts lazily, so a long array costs nothing until read.
private class JsonList<T>(private val array: JSONArray, private val convert: (Any) -> T) : AbstractMutableList<T>() {
    override val size get() = array.length()

    override fun get(index: Int) = convert(array.get(index))

    override fun set(index: Int, element: T): T = get(index).also { array.put(index, json(element)) }

    override fun removeAt(index: Int): T = get(index).also { array.remove(index) }

    override fun add(index: Int, element: T) {
        require(index == size) { "a JSON list view only appends" }
        array.put(json(element))
    }

    private fun json(element: T): Any? = (element as? DiscordObject)?.json ?: element
}
