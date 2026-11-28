// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.rest

import app.reseam.discord.phoenix.Gates
import app.reseam.discord.phoenix.host.Host
import app.reseam.discord.phoenix.host.Networking
import app.reseam.discord.phoenix.host.event.Http
import app.reseam.discord.phoenix.host.respond
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.json.JSONTokener

private val API_PATH = Regex("^/api(?:/v\\d+)?(/.*)$")
private val API_URL = Regex("^(https://[^/]+/api(?:/v\\d+)?)/")
private val PLACEHOLDER = Regex("\\{[^}]+\\}")

private fun segments(path: String) = path.split('/').drop(1)

private fun json(payload: ByteArray): Any = JSONTokener(String(payload, Charsets.UTF_8)).nextValue()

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

private class Template(val key: String) {
    val method = key.substringBefore(' ')
    val segments = segments(key.substringAfter(' '))

    fun matches(method: String, request: List<String>) = method == this.method && segments.size == request.size &&
        segments.indices.all { segments[it].startsWith("{") || segments[it] == request[it] }

    // Matching templates have the same length, so this orders them by where their literal segments are.
    val literals = segments.joinToString("") { if (it.startsWith("{")) "0" else "1" }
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

object Rest {
    private class Handler(val route: Route<*, *>, val run: (RestRequest) -> Boolean)

    private class Responder(val route: Route<*, *>, val run: (RestResponse<*>) -> Unit)

    private val handlers = CopyOnWriteArrayList<Handler>()
    private val responders = CopyOnWriteArrayList<Responder>()
    private val installed = AtomicBoolean()
    private val templates by lazy { ROUTE_TEMPLATES.map(::Template) }

    private val awaiting = ConcurrentHashMap<Int, String>()

    // Discord's own API base and headers, from the last API request it sent.
    @Volatile private var api: Pair<String, List<Pair<String, String>>>? = null

    // A handler returns false to take the request, so it is never sent.
    @Suppress("UNCHECKED_CAST")
    fun <T : RestRequest> on(route: Route<T, *>, handler: (T) -> Boolean) {
        val enabled = Gates.current()
        handlers += Handler(route) { !enabled() || handler(it as T) }
    }

    fun <T : RestRequest> edit(route: Route<T, *>, edit: (T) -> Unit) = on(route) { edit(it); true }

    fun <T : RestRequest> answer(route: Route<T, *>, answer: (T) -> Unit) = on(route) { answer(it); false }

    @Suppress("UNCHECKED_CAST")
    fun <R> onResponse(route: Route<*, R>, handler: (RestResponse<R>) -> Unit) {
        val enabled = Gates.current()
        responders += Responder(route) { if (enabled()) handler(it as RestResponse<R>) }
    }

    /**
     * Sends a GET of our own over Discord's connection, as Discord would send it. [path] fills the
     * route's placeholders in order.
     */
    fun <R> get(route: Route<*, R>, vararg path: String, query: Map<String, String> = emptyMap()): CompletableFuture<RestResponse<R>> {
        require(route.method == "GET") { "${route.key} is not a GET" }
        val (base, headers) = api ?: error("Discord has sent no API request yet")
        val values = path.iterator()
        val url = base + PLACEHOLDER.replace(route.path) { URLEncoder.encode(values.next(), "UTF-8") } +
            query.entries.joinToString("&", prefix = if (query.isEmpty()) "" else "?") { (name, value) -> "$name=${URLEncoder.encode(value, "UTF-8")}" }
        val response = CompletableFuture<RestResponse<R>>()
        Host.request(Networking.Request, Http, Http::id, { id -> Networking.Request(id, "GET", url, headers) }) { http ->
            if (http.error == null && http.status in 200..299) {
                response.complete(RestResponse(http.status, json(http.payload), route.read))
            } else {
                response.completeExceptionally(IOException("${route.key} failed with ${http.error ?: http.status}"))
            }
        }
        return response
    }

    internal fun install() {
        if (!installed.compareAndSet(false, true)) return
        Gates.within(null) {
            Host.on(Networking.Request, ::dispatch)
            Host.onEvent(Http, ::respond)
        }
    }

    private fun dispatch(request: Networking.Request): Boolean {
        if (Host.isOwn(request.id)) return true
        val base = API_URL.find(request.url)?.groupValues?.get(1) ?: return true
        api = base to request.headers
        val path = API_PATH.matchEntire(URI(request.url).rawPath)?.groupValues?.get(1) ?: return true
        val segments = segments(path)
        val route = templates.filter { it.matches(request.method, segments) }.maxByOrNull { it.literals } ?: return true
        if (responders.any { it.route.key == route.key }) awaiting[request.id] = route.key
        val registered = handlers.filter { it.route.key == route.key }
        if (registered.isEmpty()) return true
        val typed = registered.first().route.view(request)
        val keep = registered.all { it.run(typed) }
        typed.commit()
        return keep
    }

    private fun respond(http: Http) {
        val key = awaiting.remove(http.id) ?: return
        if (http.payload.isEmpty()) return
        val registered = responders.filter { it.route.key == key }
        val route = registered.first().route
        val response = RestResponse(http.status, json(http.payload), route.read)
        registered.forEach { it.run(response) }
        http.payload = response.encoded()
    }
}
