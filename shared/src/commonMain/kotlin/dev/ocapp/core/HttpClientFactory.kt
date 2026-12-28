package dev.ocapp.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

val OcappJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/** Platform HTTP engine (OkHttp on Android and JVM). */
expect fun platformHttpClient(config: io.ktor.client.HttpClientConfig<*>.() -> Unit = {}): HttpClient

fun createHttpClient(): HttpClient = platformHttpClient {
    install(ContentNegotiation) { json(OcappJson) }
}
