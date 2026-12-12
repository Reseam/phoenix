// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.rest

import app.reseam.discord.phoenix.host.Networking
import app.reseam.discord.phoenix.host.respond
import java.net.URI
import java.net.URLDecoder
import org.json.JSONObject

internal val API_PATH = Regex("^/api(?:/v\\d+)?(/.*)$")

internal fun segments(path: String) = path.split('/').drop(1)

open class Route<T : RestRequest, R>(
    val method: String,
    val path: String,
    internal val view: (Networking.Request) -> T,
    internal val read: (Any) -> R,
) {
    internal val key get() = "$method $path"
}

class RestResponse<R> internal constructor(val status: Int, private val json: Any, read: (Any) -> R) {
    val body: R by lazy { read(json) }

    internal fun encoded() = json.toString().toByteArray()
}

abstract class RestRequest(val request: Networking.Request) {
    private val uri = URI(request.url)
    private val segments = segments(API_PATH.matchEntire(uri.rawPath)!!.groupValues[1])
    private val parameters by lazy {
        uri.rawQuery.orEmpty().split('&').filter(String::isNotEmpty).groupBy(
            { decode(it.substringBefore('=')) },
            { decode(it.substringAfter('=', "")) },
        )
    }
    private var body: JSONObject? = null

    protected val json: JSONObject
        get() = body ?: (if (request.payload.isEmpty()) JSONObject() else JSONObject(String(request.payload, Charsets.UTF_8))).also { body = it }

    protected fun segment(index: Int) = decode(segments[index])

    protected fun query(name: String): String? = parameters[name]?.firstOrNull()

    protected fun queryAll(name: String): List<String> = parameters[name].orEmpty()

    protected fun required(name: String): String = query(name) ?: error("the request has no $name query parameter")

    fun respond(status: Int, body: JSONObject? = null) =
        request.respond(status, body?.toString()?.toByteArray() ?: ByteArray(0))

    internal fun commit() {
        body?.let { request.payload = it.toString().toByteArray() }
    }

    private fun decode(text: String) = URLDecoder.decode(text, "UTF-8")
}
