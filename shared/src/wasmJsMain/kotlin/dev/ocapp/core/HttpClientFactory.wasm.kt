package dev.ocapp.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.js.Js
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.URLBuilder
import io.ktor.http.takeFrom

/**
 * Browsers can't call OpenCode, Brave or most web pages directly (no CORS), so on the website
 * every request from the core goes through the ocapp proxy (a Cloudflare Worker):
 * `<base>/p?u=<original url>`, with the Supabase session token so only your account can use it.
 */
object WebProxy {
    /** e.g. "https://ocapp-proxy.<you>.workers.dev"; null = call directly. */
    var base: String? = null
    /** The current Supabase access token. */
    var token: () -> String? = { null }
}

private val ProxyPlugin = createClientPlugin("OcappProxy") {
    onRequest { request, _ ->
        val base = WebProxy.base ?: return@onRequest
        val original = request.url.buildString()
        if (original.startsWith(base)) return@onRequest
        val target = URLBuilder(base).apply {
            encodedPathSegments = listOf("", "p")
            parameters.append("u", original)
        }
        request.url.parameters.clear()
        request.url.takeFrom(target)
        WebProxy.token()?.let { request.headers.append("x-ocapp-token", it) }
    }
}

/** A client that calls hosts directly (not through the proxy): Supabase Storage allows the website's origin. */
fun directHttpClient(): HttpClient = HttpClient(Js)

actual fun platformHttpClient(config: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(Js) {
        install(ProxyPlugin)
        config()
    }
