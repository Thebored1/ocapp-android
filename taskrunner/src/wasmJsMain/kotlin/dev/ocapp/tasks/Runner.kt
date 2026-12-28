package dev.ocapp.tasks

import dev.ocapp.core.OcappJson
import dev.ocapp.core.OpenCodeGo
import dev.ocapp.core.agent.AgentRunner
import dev.ocapp.core.agent.Conversation
import dev.ocapp.core.agent.DeepResearchSetup
import dev.ocapp.core.agent.Prompts
import dev.ocapp.core.createHttpClient
import dev.ocapp.core.llm.OpenAiCompatibleClient
import dev.ocapp.core.memory.Memory
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.nowMillis
import dev.ocapp.core.sync.KeySync
import dev.ocapp.core.sync.SyncCodec
import dev.ocapp.core.sync.SyncedSettings
import dev.ocapp.core.tasks.TaskSpec
import dev.ocapp.core.tasks.Tasks
import dev.ocapp.core.tools.BraveSearchProvider
import dev.ocapp.core.tools.SearchCache
import dev.ocapp.core.tools.TavilySearchProvider
import dev.ocapp.core.tools.TinyFishSearchProvider
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolRegistry
import dev.ocapp.core.tools.WebFetchTool
import dev.ocapp.core.tools.WebSearchTool
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.promise
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.js.Promise

/**
 * Runs the scheduled tasks that are due, for every user. Called by the "tasks" Edge Function every
 * few minutes. Each task is claimed first (its next run moved on, guarded by the row's updated_at),
 * so two overlapping calls never run the same task twice.
 */
@OptIn(DelicateCoroutinesApi::class)
@JsExport
fun runDueTasks(url: String, serviceKey: String, maxRuns: Int): Promise<JsAny?> = GlobalScope.promise {
    // Never throws: a Kotlin exception doesn't cross into JavaScript readably.
    runCatching { TaskRunner(Rest(createHttpClient(), url.trimEnd('/'), serviceKey)).runDue(maxRuns) }
        .getOrElse { "failed: ${it.message ?: it::class.simpleName}" }.toJsString()
}

class TaskRunner(private val rest: Rest) {
    private val http = createHttpClient()

    suspend fun runDue(maxRuns: Int): String {
        val now = nowMillis()
        val rows = rest.get("memories", "kind=eq.task&deleted_at=is.null&select=*")
        // A run the server stopped mid-way (time or CPU limit) never records its end: say so.
        rows.forEach { row ->
            val m = SyncCodec.memoryFromJson(row)
            val spec = Tasks.spec(m) ?: return@forEach
            if (spec.lastResult == "running" && (spec.lastRunAt ?: now) < now - 15 * 60_000L) runCatching {
                val failed = Tasks.withSpec(m, spec.copy(lastResult = "failed: stopped by the server's time limit before it finished"), now)
                rest.upsert("memories", listOf(JsonObject(SyncCodec.memoryToJson(failed, row.s("user_id")!!) + ("user_id" to JsonPrimitive(row.s("user_id")!!)))))
            }
        }
        val due = rows.mapNotNull { row ->
            val m = SyncCodec.memoryFromJson(row)
            val spec = Tasks.spec(m) ?: return@mapNotNull null
            if (!spec.active || (spec.nextRunAt ?: Long.MAX_VALUE) > now) return@mapNotNull null
            Due(row, m, spec)
        }.sortedBy { it.spec.nextRunAt }.take(maxRuns)
        val report = due.map { d ->
            runCatching { runOne(d, now) }.getOrElse { e -> "\"${d.memory.title}\": failed: ${e.message?.take(200)}" }
        }
        return if (report.isEmpty()) "nothing due (${rows.size} tasks)" else report.joinToString("\n")
    }

    private data class Due(val row: JsonObject, val memory: Memory, val spec: TaskSpec)

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    private suspend fun runOne(d: Due, now: Long): String {
        val userId = d.row.s("user_id") ?: error("task without a user")
        // 1. Claim it: move the next run on before running, only if nobody changed the row meanwhile.
        val next = Tasks.nextRun(d.spec.copy(runs = d.spec.runs + 1), now)
        val claimed = d.spec.copy(
            nextRunAt = next, lastRunAt = now, runs = d.spec.runs + 1, lastResult = "running",
            status = if (next == null) TaskSpec.DONE else d.spec.status,
        )
        val claimedMemory = Tasks.withSpec(d.memory, claimed, now)
        val won = rest.patch("memories", "id=${rest.eq(d.row.s("id")!!)}&updated_at=${rest.eq(d.row.s("updated_at")!!)}",
            buildJsonObject {
                put("body", claimedMemory.body); put("summary", claimedMemory.summary); put("updated_at", SyncCodec.iso(now))
            })
        if (won.isEmpty()) return "\"${d.memory.title}\": skipped (changed meanwhile)"

        // 2. The user's keys and settings, as the apps sync them.
        val keys = rest.get("user_keys", "user_id=${rest.eq(userId)}&select=keys").firstOrNull()?.get("keys")?.jsonObject
            ?.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull.orEmpty() }.orEmpty()
        val goKey = keys["opencode_go"]?.ifBlank { null } ?: return finish(d, claimedMemory, claimed, "failed: no OpenCode Go key", userId)
        val settings = SyncedSettings.decode(keys[KeySync.SETTINGS]) ?: SyncedSettings()
        val llm = OpenAiCompatibleClient(http, goKey, OpenCodeGo.CHAT_URLS, OpenCodeGo.MODELS_URL, OpenCodeGo.USAGE_URL)
        val info = runCatching { llm.listModelInfo() }.getOrDefault(emptyList()).associateBy { it.id }
        val model = settings.defaultModel ?: settings.helperModel ?: DeepResearchSetup.FALLBACK

        // 3. The same conversation the apps build, on this user's data.
        val store = ServerStore(rest, userId)
        val tools = buildList<Tool> {
            val provider = settings.searchProvider
            keys["search_$provider"]?.ifBlank { null }?.let { key ->
                add(WebSearchTool(when (provider) {
                    "tavily" -> TavilySearchProvider(http, key)
                    "brave" -> BraveSearchProvider(http, key)
                    else -> TinyFishSearchProvider(http, key)
                }, SearchCache()))
            }
            add(WebFetchTool(http))
        }
        val deep = DeepResearchSetup(
            workerModels = { DeepResearchSetup.pool(settings.workerModels, info) },
            today = { SyncCodec.iso(nowMillis()).substringBefore('T') },
            effortFor = DeepResearchSetup.efforts(info),
        )
        val conv = Conversation(store, AgentRunner(llm, ToolRegistry(tools)), deep = deep,
            sentAt = { sentAt(nowMillis(), d.spec.utcOffsetMinutes) },
            memory = store.takeIf { settings.memory }, memoryCurated = true,
            tagCheckModel = { settings.helperModel }, memoryModel = { settings.helperModel },
            instructions = { keys["instructions"]?.ifBlank { null } },
            photos = dev.ocapp.core.memory.SupabasePhotoStore(http, rest.url, rest.serviceKey, token = { rest.serviceKey }, userId = { userId }),
            seesImages = { m -> info[m]?.seesImages == true }) { Prompts.orchestrator() }

        // 4. The task's own chat (made on the first run), then one quick-mode turn in it. The prompt is
        // self-contained and memory has the rest, so it doesn't need the chat it was asked for in.
        val chatId = d.spec.runChatId?.takeIf { store.chat(it)?.deletedAt == null } ?: run {
            val chat = Chat(title = d.memory.title, modelId = model)
            store.upsertChat(chat)
            chat.id
        }
        store.chat(chatId)?.takeIf { it.modelId == null }?.let { store.upsertChat(it.copy(modelId = model)) }
        val withChat = claimed.copy(runChatId = chatId)
        val origin = d.spec.chatId?.let { store.chat(it)?.title }?.takeIf { it.isNotBlank() }
        val answer = try { conv.send(chatId, "[Scheduled task \"${d.memory.title}\", ${Tasks.describe(d.spec)}" +
            (origin?.let { ": set up in the chat \"$it\" (read it with chat_read if you need its context). " } ?: ". ") +
            "The user isn't here now; do it and write the result for them to read later.]\n\n${d.spec.prompt}",
            attachments = listOf(Part.RunSettings(research = DeepResearchSetup.MODE_QUICK))) }
        catch (e: Throwable) {
            // Record it on the task (shown in Settings), not just in the function's log.
            return finish(d, claimedMemory, withChat, "failed: ${e::class.simpleName}: ${e.message?.take(300)}", userId)
        }
        val result = when (answer.status) {
            MessageStatus.Complete -> "ok"
            MessageStatus.Error -> "failed: " + (answer.parts.filterIsInstance<Part.Error>().firstOrNull()?.message?.take(160) ?: "error")
            else -> "unfinished"
        }
        return finish(d, claimedMemory, withChat, result, userId)
    }

    /** Record how the run went (and the chat it wrote to). */
    private suspend fun finish(d: Due, claimedMemory: Memory, spec: TaskSpec, result: String, userId: String): String {
        val done = Tasks.withSpec(claimedMemory, spec.copy(lastResult = result), nowMillis())
        rest.upsert("memories", listOf(JsonObject(SyncCodec.memoryToJson(done, userId) + ("user_id" to JsonPrimitive(userId)))))
        return "\"${d.memory.title}\": $result"
    }

    /** "Tue 1 Dec 2026, 07:00 (GMT+5:30)": the stamp on the task's question, in the creator's time. */
    private fun sentAt(now: Long, offsetMinutes: Int): String {
        val local = now + offsetMinutes * 60_000L
        val iso = SyncCodec.iso(local)   // 2026-12-01T07:00:00Z, shifted
        val date = iso.substringBefore('T')
        val time = iso.substringAfter('T').take(5)
        val sign = if (offsetMinutes >= 0) "+" else "-"
        val abs = kotlin.math.abs(offsetMinutes)
        val zone = "GMT$sign${abs / 60}" + (if (abs % 60 != 0) ":" + (abs % 60).toString().padStart(2, '0') else "")
        return "$date, $time ($zone)"
    }
}
