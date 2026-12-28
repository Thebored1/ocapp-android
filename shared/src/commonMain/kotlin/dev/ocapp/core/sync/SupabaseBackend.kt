package dev.ocapp.core.sync

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.AuthConfig
import io.github.jan.supabase.auth.FlowType
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive

/** [configureAuth] lets the Android app set its deep-link scheme/host for email links. */
fun createOcappSupabase(
    url: String,
    anonKey: String,
    configureAuth: AuthConfig.() -> Unit = {},
): SupabaseClient = createSupabaseClient(url, anonKey) {
    // The default 10 s cut off big sync pages on slow connections ("sync failed" on a fresh page).
    requestTimeout = kotlin.time.Duration.parse("60s")
    install(Auth) {
        flowType = FlowType.PKCE
        configureAuth()
    }
    install(Postgrest)
}

/** Email + password account. */
class Account(private val client: SupabaseClient) {
    /** Signed-in email, or null. */
    val email: Flow<String?> = client.auth.sessionStatus.map { (it as? SessionStatus.Authenticated)?.session?.user?.email }

    /** True once the stored session has been loaded (so "signed out" is real, not just "not loaded yet"). */
    val ready: Flow<Boolean> = client.auth.sessionStatus.map { it !is SessionStatus.Initializing }

    fun userId(): String? = client.auth.currentUserOrNull()?.id

    /** The session's access token, for calls outside PostgREST (memory photos in Storage). */
    fun accessToken(): String? = client.auth.currentAccessTokenOrNull()

    suspend fun signIn(email: String, password: String) = client.auth.signInWith(Email) {
        this.email = email.trim(); this.password = password
    }

    /** Returns true if the account is usable right away, false if Supabase wants the email confirmed first. */
    suspend fun signUp(email: String, password: String): Boolean {
        client.auth.signUpWith(Email) { this.email = email.trim(); this.password = password }
        return client.auth.currentSessionOrNull() != null
    }

    suspend fun signOut() = client.auth.signOut()
}

/** [SyncRemote] over Supabase PostgREST. Row Level Security scopes every query to the signed-in user. */
class SupabaseRemote(private val client: SupabaseClient) : SyncRemote {
    override suspend fun upsertChats(rows: List<JsonObject>) {
        client.from("chats").upsert(rows.map(::withoutNul)) { onConflict = "id" }
    }

    override suspend fun upsertMessages(rows: List<JsonObject>) {
        client.from("messages").upsert(rows.map(::withoutNul)) { onConflict = "id" }
    }

    override suspend fun upsertMemories(rows: List<JsonObject>) {
        client.from("memories").upsert(rows.map(::withoutNul)) { onConflict = "id" }
    }

    override suspend fun memoriesSince(cursor: String?, limit: Int): List<JsonObject> = since("memories", cursor, limit)

    override suspend fun chatsSince(cursor: String?, limit: Int): List<JsonObject> = since("chats", cursor, limit)
    override suspend fun messagesSince(cursor: String?, limit: Int): List<JsonObject> = since("messages", cursor, limit)

    private suspend fun since(table: String, cursor: String?, limit: Int): List<JsonObject> =
        client.from(table).select {
            if (cursor != null) filter { gt("server_updated_at", cursor) }
            order("server_updated_at", Order.ASCENDING)
            limit(limit.toLong())
        }.decodeList<JsonObject>()

    override suspend fun getKeys(): Map<String, String>? =
        client.from("user_keys").select().decodeList<JsonObject>().firstOrNull()?.let { row ->
            (row["keys"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap()
        }

    override suspend fun putKeys(keys: Map<String, String>) {
        val uid = requireNotNull(client.auth.currentUserOrNull()?.id) { "Not signed in" }
        client.from("user_keys").upsert(buildJsonObject {
            put("user_id", uid)
            put("keys", JsonObject(keys.mapValues { JsonPrimitive(it.value) }))
        }) { onConflict = "user_id" }
    }
}

/**
 * Postgres can't store U+0000 in text or jsonb ("\u0000 cannot be converted to text"), and one such
 * character (say, binary bytes in a command's output) made every later upload fail, so sync stalled.
 * Swap it for U+FFFD everywhere in a row before sending it.
 */
internal fun withoutNul(e: JsonElement): JsonElement = when (e) {
    is JsonObject -> JsonObject(e.entries.associate { (k, v) -> k.replace('\u0000', '\uFFFD') to withoutNul(v) })
    is JsonArray -> JsonArray(e.map(::withoutNul))
    is JsonPrimitive -> if (e.isString && e.content.contains('\u0000')) JsonPrimitive(e.content.replace('\u0000', '\uFFFD')) else e
}

internal fun withoutNul(row: JsonObject): JsonObject = withoutNul(row as JsonElement) as JsonObject
