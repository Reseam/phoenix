// SPDX-FileCopyrightText: 2026 Reseam contributors <https://reseam.app>
// SPDX-License-Identifier: AGPL-3.0-or-later

package app.reseam.discord.phoenix.rest

import app.reseam.discord.phoenix.Gates
import app.reseam.discord.phoenix.host.Host
import app.reseam.discord.phoenix.host.Networking
import app.reseam.discord.phoenix.host.event.Http
import app.reseam.discord.phoenix.json.DiscordObject
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import org.json.JSONTokener

private val API_URL = Regex("^(https://[^/]+/api(?:/v\\d+)?)/")
private val PLACEHOLDER = Regex("\\{[^}]+\\}")
private const val CONTENT_TYPE = "Content-Type"
private const val TOO_MANY_REQUESTS = 429

// A response without content, such as a 204, reads as JSON null.
private fun json(payload: ByteArray): Any = if (payload.isEmpty()) JSONObject.NULL else JSONTokener(String(payload, Charsets.UTF_8)).nextValue()

private val Http.retryAfterMs: Long?
    get() = if (status == TOO_MANY_REQUESTS) (json(payload) as? JSONObject)?.run { (getDouble("retry_after") * 1000).toLong() } else null

private class Template(val key: String) {
    val method = key.substringBefore(' ')
    val segments = segments(key.substringAfter(' '))

    fun matches(method: String, request: List<String>) = method == this.method && segments.size == request.size &&
        segments.indices.all { segments[it].startsWith("{") || segments[it] == request[it] }

    // Matching templates have the same length, so this orders them by where their literal segments are.
    val literals = segments.joinToString("") { if (it.startsWith("{")) "0" else "1" }
}

object Rest {
    private class Handler(val route: Route<*, *>, val run: (RestRequest) -> Boolean)

    private class Responder(val route: Route<*, *>, val run: (Networking.Request, RestResponse<*>) -> Unit)

    private class Awaited(val key: String, val request: Networking.Request)

    private val handlers = CopyOnWriteArrayList<Handler>()
    private val responders = CopyOnWriteArrayList<Responder>()
    private val installed = AtomicBoolean()
    private val templates by lazy { ROUTE_TEMPLATES.map(::Template) }

    private val awaiting = ConcurrentHashMap<Int, Awaited>()
    private val retries by lazy { Executors.newSingleThreadScheduledExecutor { Thread(it, "Reseam-Rest").apply { isDaemon = true } } }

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

    fun <R> onResponse(route: Route<*, R>, handler: (RestResponse<R>) -> Unit) = respondTo(route) { _, response -> handler(response) }

    // [handler] also gets the request the response answers, as the route types it.
    fun <T : RestRequest, R> onResponse(route: Route<T, R>, handler: (T, RestResponse<R>) -> Unit) =
        respondTo(route) { request, response -> handler(route.view(request), response) }

    @Suppress("UNCHECKED_CAST")
    private fun <R> respondTo(route: Route<*, R>, handler: (Networking.Request, RestResponse<R>) -> Unit) {
        val enabled = Gates.current()
        responders += Responder(route) { request, response -> if (enabled()) handler(request, response as RestResponse<R>) }
    }

    /**
     * Sends a GET of our own over Discord's connection, as Discord would send it. [path] fills the
     * route's placeholders in order.
     */
    fun <R> get(route: Route<*, R>, vararg path: String, query: Map<String, String> = emptyMap()): CompletableFuture<RestResponse<R>> {
        require(route.method == "GET") { "${route.key} is not a GET" }
        return send(route, path, query, null)
    }

    /** Sends a request of our own with a JSON [body], such as a PATCH, the same way as [get]. */
    fun <R> send(route: Route<*, R>, body: DiscordObject, vararg path: String, query: Map<String, String> = emptyMap()): CompletableFuture<RestResponse<R>> {
        require(route.method != "GET") { "${route.key} takes no body" }
        return send(route, path, query, body)
    }

    /** Sends a request of our own without a body, such as a DELETE, the same way as [get]. */
    fun <R> send(route: Route<*, R>, vararg path: String, query: Map<String, String> = emptyMap()): CompletableFuture<RestResponse<R>> {
        require(route.method != "GET") { "${route.key} is a GET" }
        return send(route, path, query, null)
    }

    private fun <R> send(route: Route<*, R>, path: Array<out String>, query: Map<String, String>, body: DiscordObject?): CompletableFuture<RestResponse<R>> {
        val (base, discordHeaders) = api ?: error("Discord has sent no API request yet")
        val values = path.iterator()
        val url = base + PLACEHOLDER.replace(route.path) { URLEncoder.encode(values.next(), "UTF-8") } +
            query.entries.joinToString("&", prefix = if (query.isEmpty()) "" else "?") { (name, value) -> "$name=${URLEncoder.encode(value, "UTF-8")}" }
        val headers = discordHeaders.filterNot { it.first.equals(CONTENT_TYPE, ignoreCase = true) } +
            listOfNotNull((CONTENT_TYPE to "application/json").takeIf { body != null })
        val payload = body?.json?.toString()?.toByteArray() ?: ByteArray(0)
        val response = CompletableFuture<RestResponse<R>>()
        exchange({ id -> Networking.Request(id, route.method, url, headers, payload = payload) }) { http ->
            if (http.error == null && http.status in 200..299) {
                response.complete(RestResponse(http.status, json(http.payload), route.read))
            } else {
                response.completeExceptionally(IOException("${route.key} failed with ${http.error ?: http.status}"))
            }
        }
        return response
    }

    // Sends a request again when Discord gets too many at once, after the wait Discord asks for.
    private fun exchange(request: (id: Int) -> Networking.Request, answered: (Http) -> Unit) {
        Host.request(Networking.Request, Http, Http::id, request) { http ->
            val wait = http.retryAfterMs
            if (wait == null) answered(http) else retries.schedule({ exchange(request, answered) }, wait, TimeUnit.MILLISECONDS)
        }
    }

    internal fun install() {
        if (!installed.compareAndSet(false, true)) return
        Gates.within(null) {
            Host.on(Networking.Request, ::dispatch)
            Host.onEvent(Http, ::respond)
        }
    }

    private fun dispatch(request: Networking.Request): Boolean {
        val base = API_URL.find(request.url)?.groupValues?.get(1) ?: return true
        api = base to request.headers
        val path = API_PATH.matchEntire(URI(request.url).rawPath)?.groupValues?.get(1) ?: return true
        val segments = segments(path)
        val route = templates.filter { it.matches(request.method, segments) }.maxByOrNull { it.literals } ?: return true
        if (responders.any { it.route.key == route.key }) awaiting[request.id] = Awaited(route.key, request)
        val registered = handlers.filter { it.route.key == route.key }
        if (registered.isEmpty()) return true
        val typed = registered.first().route.view(request)
        val keep = registered.all { it.run(typed) }
        typed.commit()
        return keep
    }

    private fun respond(http: Http) {
        val awaited = awaiting.remove(http.id) ?: return
        if (http.payload.isEmpty()) return
        val registered = responders.filter { it.route.key == awaited.key }
        val response = RestResponse(http.status, json(http.payload), registered.first().route.read)
        registered.forEach { it.run(awaited.request, response) }
        http.payload = response.encoded()
    }
}
