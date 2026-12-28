package dev.ocapp.core

import dev.ocapp.core.llm.OpenAiMessages
import dev.ocapp.core.memory.InMemoryMemoryRepository
import dev.ocapp.core.memory.InMemoryPhotoStore
import dev.ocapp.core.memory.Memory
import dev.ocapp.core.memory.MemoryTools
import dev.ocapp.core.memory.Photos
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MemoryPhotosTest {
    private val img = Part.Image("whiteboard.jpg", "image/jpeg", "QUJD", 800, 600)

    @Test
    fun aPhotoIsStoredAndReferencedThenAttachedOnReadForVisionModels() = runTest {
        val repo = InMemoryMemoryRepository()
        repo.upsertMemory(Memory(title = "Mercury", body = "- Canvas notes"))
        val photos = InMemoryPhotoStore()
        val add = MemoryTools.all(repo, photos, { listOf(img) }).first { it.name == MemoryTools.ADD_PHOTO }
        val r = add.execute(buildJsonObject { put("title", "Mercury"); put("photo", 1); put("caption", "Canvas layout sketch") })
        assertTrue(!r.isError, r.text)
        val body = repo.memories().first { it.title == "Mercury" }.body
        val (caption, id) = Photos.refs(body).single()
        assertEquals("Canvas layout sketch", caption)
        assertEquals("QUJD", photos.photos[id])

        // A model that sees images gets the photo with the read; one that doesn't sees the caption only.
        val visionRead = MemoryTools.all(repo, photos, attachPhotos = true).first { it.name == MemoryTools.READ }
        val seen = visionRead.execute(buildJsonObject { put("title", "Mercury") })
        assertEquals(listOf(id), seen.photos)
        val textRead = MemoryTools.all(repo, photos).first { it.name == MemoryTools.READ }
        val text = textRead.execute(buildJsonObject { put("title", "Mercury") })
        assertTrue(text.photos.isEmpty() && "only the caption" in text.text, text.text)

        // The request carries the image right after that step's tool results.
        val msg = Message(chatId = "c", parentId = null, role = Role.Assistant, parts = listOf(
            Part.ToolCall("t1", MemoryTools.READ, """{"title":"Mercury"}"""),
            Part.ToolResult("t1", MemoryTools.READ, seen.text, photos = seen.photos),
        ))
        val sent = OpenAiMessages.build(null, listOf(msg)) { photos.cached(it) }.toString()
        assertTrue(sent.indexOf("\"role\":\"tool\"") < sent.indexOf("data:image/jpeg;base64,QUJD"), sent)
        assertTrue("image_url" !in OpenAiMessages.build(null, listOf(msg)).toString())
    }
}
