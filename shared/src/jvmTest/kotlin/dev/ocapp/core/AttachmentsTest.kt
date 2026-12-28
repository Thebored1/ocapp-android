package dev.ocapp.core

import dev.ocapp.core.agent.HistoryView
import dev.ocapp.core.attach.Attachments
import dev.ocapp.core.llm.OpenAiMessages
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.tools.RecallTool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttachmentsTest {
    private val img = Part.Image("cat.jpg", "image/jpeg", "QUJD")
    private val file = Part.File("notes.md", "text/markdown", "# Plan\nship on friday", size = 20, kind = "md")

    @Test
    fun userTurnSendsFilesAsTextAndPhotosAsImageParts() {
        val m = Message(chatId = "c", parentId = null, role = Role.User, parts = listOf(file, img, Part.Text("What's in these?")))
        val msg = OpenAiMessages.build(null, listOf(m)).single().jsonObject
        val content = msg["content"] as JsonArray
        val text = content[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text.startsWith("<attached_file name=\"notes.md\" kind=\"md\">\n# Plan\nship on friday\n</attached_file>"), text)
        assertTrue(text.endsWith("What's in these?"))
        assertEquals("data:image/jpeg;base64,QUJD", content[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content)
    }

    @Test
    fun plainQuestionsStayPlainStrings() {
        val m = Message(chatId = "c", parentId = null, role = Role.User, parts = listOf(file, Part.Text("Summarize")))
        val content = OpenAiMessages.build(null, listOf(m)).single().jsonObject["content"]!!.jsonPrimitive.content
        assertTrue(content.contains("ship on friday") && content.endsWith("Summarize"))
    }

    @Test
    fun olderAttachmentsBecomeNotes() {
        val turns = (1..3).map { i -> Message(chatId = "c", parentId = null, role = Role.User, parts = listOf(img, file, Part.Text("q$i"))) }
        val view = HistoryView.trimOldAttachments(turns)
        assertTrue(view[0].parts.none { it is Part.Image || it is Part.File })
        assertTrue(view[0].text.contains("[Photo attached earlier: cat.jpg") && view[0].text.contains("[File attached earlier: notes.md"))
        assertTrue(view[1].parts.any { it is Part.Image } && view[2].parts.any { it is Part.File })   // newest two kept
    }

    @Test
    fun readsTextWordAndRejectsBinary() {
        assertEquals("hello", Attachments.readDocument("a.txt", "text/plain", "﻿hello".toByteArray())!!.text)
        assertEquals("kt", Attachments.readDocument("Main.kt", "application/octet-stream", "fun main() {}".toByteArray())!!.kind)
        val docx = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry("word/document.xml"))
                z.write("<w:document><w:body><w:p><w:r><w:t>Hello &amp; welcome</w:t></w:r></w:p><w:p><w:r><w:t>Line two</w:t></w:r></w:p></w:body></w:document>".toByteArray())
                z.closeEntry()
            }
        }.toByteArray()
        assertEquals("Hello & welcome\nLine two", Attachments.readDocument("brief.docx", "application/octet-stream", docx)!!.text)
        assertNull(Attachments.readDocument("archive.zip", "application/zip", byteArrayOf(1, 2, 3)))
        val long = Attachments.readDocument("big.txt", "text/plain", "x".repeat(Attachments.MAX_TEXT + 10).toByteArray())!!
        assertTrue(long.truncated && long.text.length == Attachments.MAX_TEXT)
    }

    @Test
    fun recallSearchesAttachedFiles() = runBlocking {
        val m = Message(chatId = "c", parentId = null, role = Role.User, parts = listOf(file, Part.Text("plan?")))
        val out = RecallTool { listOf(m) }.execute(buildJsonObject { put("query", "friday") })
        assertTrue("file notes.md" in out.text && "ship on friday" in out.text, out.text)
    }
}
