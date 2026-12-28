package dev.ocapp.core

/**
 * OpenCode Go connection settings.
 *
 * One key for every model. Each model has a native wire format, but OpenCode
 * translates, so v1 talks to all text models through one OpenAI-compatible adapter.
 * Chat path confirmed by scripts/probe_opencode_go.py on 2026-11-25: /v1/chat/completions.
 * The second URL is only a fallback if that ever 404s.
 *
 * Every chat request must carry `x-opencode-session` (one per conversation) and the
 * app's own user agent; see OpenAiCompatibleClient.
 */
object OpenCodeGo {
    const val BASE_URL = "https://opencode.ai/inference/go"
    val CHAT_URLS = listOf(
        "$BASE_URL/v1/chat/completions",
        "$BASE_URL/openai/v1/chat/completions",
    )
    const val MODELS_URL = "$BASE_URL/v1/models"
    const val USAGE_URL = "$BASE_URL/v1/usage"
}
