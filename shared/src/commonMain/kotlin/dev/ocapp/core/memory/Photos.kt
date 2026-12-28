package dev.ocapp.core.memory

import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Photos kept in memory: a whiteboard, a diagram, a page the user wanted remembered. The entry's
 * Markdown holds a reference, `![caption](photo:<id>)`, so text-only models still read the caption;
 * the JPEG itself lives in a private storage bucket, one folder per user.
 */
interface PhotoStore {
    /** Saves a JPEG (base64) under [id]. */
    suspend fun put(id: String, base64: String)
    /** The JPEG as base64, or null when it's gone or can't be fetched. */
    suspend fun get(id: String): String?
    /** Already fetched in this process (for building requests without waiting). */
    fun cached(id: String): String?
    suspend fun delete(id: String)
}

object Photos {
    const val BUCKET = "memory-photos"
    /** Photos attached to the model's request per memory read, at most. */
    const val MAX_PER_READ = 3

    val REF = Regex("""!\[([^\]\n]*)]\(photo:([A-Za-z0-9-]+)\)""")

    /** (caption, id) for each photo in [body], in order. */
    fun refs(body: String): List<Pair<String, String>> = REF.findAll(body).map { it.groupValues[1] to it.groupValues[2] }.toList()

    fun ref(id: String, caption: String) = "![${caption.replace(Regex("[\\[\\]\\n]"), " ").trim()}](photo:$id)"
}

/** Recently used photos, kept in memory (base64), oldest dropped first. */
class PhotoCache(private val max: Int = 40) {
    private val map = LinkedHashMap<String, String>()
    fun get(id: String): String? = map.remove(id)?.also { map[id] = it }
    fun put(id: String, data: String) {
        map.remove(id); map[id] = data
        while (map.size > max) map.remove(map.keys.first())
    }
    fun remove(id: String) { map.remove(id) }
}

/**
 * Supabase Storage over its REST API: `<bucket>/<user id>/<photo id>.jpg`. The apps sign requests
 * with the user's session (policies limit each user to their own folder); the task runner uses
 * the service key and the user's id.
 */
@OptIn(ExperimentalEncodingApi::class)
class SupabasePhotoStore(
    private val http: HttpClient,
    private val url: String,
    /** The project's API key (anon in the apps, service key on the server). */
    private val apiKey: String,
    /** Bearer token: the user's access token, or the service key. */
    private val token: () -> String?,
    private val userId: () -> String?,
    private val cache: PhotoCache = PhotoCache(),
) : PhotoStore {
    private fun path(id: String): String? = userId()?.let { "$url/storage/v1/object/${Photos.BUCKET}/$it/$id.jpg" }

    override suspend fun put(id: String, base64: String) {
        val target = path(id) ?: error("Sign in to save photos")
        val r = http.post(target) {
            header("apikey", apiKey)
            token()?.let { header("Authorization", "Bearer $it") }
            header("x-upsert", "true")
            contentType(ContentType.Image.JPEG)
            setBody(Base64.decode(base64))
        }
        if (!r.status.isSuccess()) error("Couldn't save the photo (${r.status.value}): ${r.bodyAsText().take(200)}")
        cache.put(id, base64)
    }

    override suspend fun get(id: String): String? {
        cache.get(id)?.let { return it }
        val target = path(id) ?: return null
        val r = runCatching {
            http.get(target) {
                header("apikey", apiKey)
                token()?.let { header("Authorization", "Bearer $it") }
            }
        }.getOrNull() ?: return null
        if (r.status == HttpStatusCode.NotFound || !r.status.isSuccess()) return null
        return Base64.encode(r.bodyAsBytes()).also { cache.put(id, it) }
    }

    override fun cached(id: String): String? = cache.get(id)

    override suspend fun delete(id: String) {
        cache.remove(id)
        val target = path(id) ?: return
        runCatching {
            http.delete(target) {
                header("apikey", apiKey)
                token()?.let { header("Authorization", "Bearer $it") }
            }
        }
    }
}

/** For tests and the CLI. */
class InMemoryPhotoStore : PhotoStore {
    val photos = LinkedHashMap<String, String>()
    override suspend fun put(id: String, base64: String) { photos[id] = base64 }
    override suspend fun get(id: String) = photos[id]
    override fun cached(id: String) = photos[id]
    override suspend fun delete(id: String) { photos.remove(id) }
}
