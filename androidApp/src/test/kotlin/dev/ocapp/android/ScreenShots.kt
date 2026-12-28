package dev.ocapp.android

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import dev.ocapp.android.ui.chat.ChatContent
import dev.ocapp.android.ui.chat.ModelMenuState
import dev.ocapp.android.ui.chats.ChatListContent
import dev.ocapp.android.ui.theme.OcappTheme
import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Part
import dev.ocapp.core.model.Role
import dev.ocapp.core.model.Usage
import org.junit.Rule
import org.junit.Test

/**
 * Renders the main screens to PNGs without a phone:
 *   ./gradlew :androidApp:recordPaparazziDebug  → androidApp/src/test/snapshots/images/
 * Uses the app palette (paper / black + orange).
 */
class ScreenShots {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, maxPercentDifference = 0.1)

    private val now = 1_795_600_000_000L
    private val min = 60_000L

    private fun shot(dark: Boolean, content: @Composable () -> Unit) =
        paparazzi.snapshot {
            // Compose resources (the home painting) need the Android context outside a real app.
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalInspectionMode provides true) {
                org.jetbrains.compose.resources.PreviewContextConfigurationEffect()
                OcappTheme(dark = dark) { content() }
            }
        }

    // ---- Chat list ----

    private val chats = listOf(
        Chat(id = "iceland", title = "Population of Iceland per Statistics Iceland", modelId = "deepseek-v4.1-flash", updatedAt = now - 2 * min),
        Chat(title = "RAG evaluation papers 2025–2026", modelId = "deepseek-v4.1-flash", pinned = true, updatedAt = now - 3 * 24 * 60 * min),
        Chat(title = "Iceland: growth since 2000", modelId = "deepseek-v4.1-flash", forkedFromChatId = "iceland", updatedAt = now - 50 * min),
        Chat(title = "Iceland: compare with Faroe Islands", modelId = "deepseek-v4.1-flash", forkedFromChatId = "iceland", updatedAt = now - 70 * min),
        Chat(title = "Best e-reader for PDFs", modelId = "kimi-k3.1-pro", updatedAt = now - 26 * 60 * min),
        Chat(title = "Tax rules for freelancers", modelId = "deepseek-v4.1-flash", updatedAt = now - 9 * 24 * 60 * min),
    )

    @Composable private fun List(chats: List<Chat>?, hasKey: Boolean = true, running: Set<String> = emptySet()) =
        ChatListContent(chats, running, hasKey, {}, {}, {}, {}, { _, _ -> }, {}, now = now)

    @Test fun chatListDark() = shot(true) { List(chats, running = setOf(chats[0].id)) }
    @Test fun chatListLight() = shot(false) { List(chats) }
    @Test fun chatListSearch() = shot(true) {
        val hits = listOf(
            dev.ocapp.core.data.ChatHit(chats[0], titleMatch = true, snippets = listOf(
                "…the population of Iceland was 389,444 on 1 October 2026, up 1.9% on a year…",
                "What is the population of Iceland according to its statistics office?"), count = 7),
            dev.ocapp.core.data.ChatHit(chats[3], titleMatch = true, snippets = emptyList(), count = 0),
            dev.ocapp.core.data.ChatHit(chats[1], titleMatch = false, snippets = listOf(
                "…benchmarks built from Iceland's open statistics portal were used as a held-out…"), count = 1),
        )
        ChatListContent(chats, emptySet(), true, {}, {}, {}, {}, { _, _ -> }, {}, now = now,
            search = { hits }, initialQuery = "iceland")
    }
    private val memories = listOf(
        dev.ocapp.core.memory.Memory.emptyProfile(now - 3 * min).copy(body = "- Builds electronics projects at weekends\n- Wants sources with every claim\n- Prefers tables for comparisons"),
        dev.ocapp.core.memory.Memory(title = "Mercury", group = "Projects", summary = "Weather station build: sensors, power and enclosure", body = "## Where it stands\n- ESP32-C6 board chosen; one 18650 cell lasts about 40 days\n- BME280 reads 1.2 °C high inside the case, so it moves to its own vent\n\n## Open questions\n- Is a 1 W solar panel enough in December?", updatedAt = now - 2 * 60 * min),
        dev.ocapp.core.memory.Memory(title = "Game theory", group = "University", summary = "Auctions and Nash equilibria", body = "Second-price auctions…", updatedAt = now - 4 * 24 * 60 * min),
    )

    @Test fun memorySettings() = shot(true) {
        dev.ocapp.android.ui.theme.Paper {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) {
                dev.ocapp.android.ui.memory.MemorySection(true, memories, dev.ocapp.core.memory.MemoryKeeper.Build(3, 12, "Iceland population", 4), null, true,
                    {}, {}, {}, now = now)
            }
        }
    }
    @Test fun memoryEntry() = shot(false) {
        dev.ocapp.android.ui.memory.MemoryScreen(memories[1], isNew = false, onSave = {}, onDelete = {}, onBack = {})
    }
    @Test fun chatListEmptyNoKey() = shot(true) { List(emptyList(), hasKey = false) }
    @Test fun chatListEmptyLight() = shot(false) { List(emptyList()) }

    // ---- Chat ----

    private val q = Message(chatId = "c", parentId = null, role = Role.User,
        parts = listOf(Part.Text("What is the population of Iceland according to its statistics office?")), createdAt = now - 3 * min)
    private val answerParts = listOf(
        Part.Text("Let me check Statistics Iceland directly."),
        Part.ToolCall("1", "web_search", "{}"), Part.ToolResult("1", "web_search", "…", summary = "Searched: Iceland population Statistics Iceland 2026"),
        Part.ToolCall("2", "web_fetch", "{}"), Part.ToolResult("2", "web_fetch", "…", summary = "Read: Population in the 3rd quarter 2026 – Statistics Iceland"),
        Part.Source("https://www.statice.is/publications/news-archive/inhabitants/population-in-the-3rd-quarter-2026/", "Population in the 3rd quarter 2026"),
        Part.ToolCall("3", "web_fetch", "{}"), Part.ToolResult("3", "web_fetch", "…", summary = "Read: Population 1 January 2026 – Statistics Iceland"),
        Part.Source("https://www.statice.is/publications/news-archive/inhabitants/population-1-january-2026/", "Population 1 January 2026"),
        Part.Text(
            "**Statistics Iceland puts the population at 397,710** at the end of Q3 2026 " +
                "([Statistics Iceland, 13 Nov 2026](https://www.statice.is)).\n\n" +
                "- 203,720 males, 193,750 females\n- 253,680 in the capital region\n\n" +
                "On 1 January 2026 it was **394,324**, up 1.3% on a year earlier."
        ),
    )
    private val a = Message(chatId = "c", parentId = q.id, role = Role.Assistant, parts = answerParts, modelId = "deepseek-v4.1-flash",
        usage = Usage(9000, 462, 5100, requests = 4), createdAt = now - 2 * min, updatedAt = now - 2 * min + 14_000)

    @Composable private fun Chat(
        path: kotlin.collections.List<Message>, live: LiveRun? = null, online: Boolean = true, input: String = "",
        positions: Map<String, Pair<Int, Int>> = emptyMap(), forked: Boolean = false, research: String? = null,
        noMemory: Boolean = false, title: String = "Population of Iceland",
    ) = ChatContent(
        title = if (path.isEmpty()) "" else title, modelId = "deepseek-v4.1-flash", forked = forked,
        path = path, position = { positions[it] ?: (1 to 1) }, live = live, online = online, input = input,
        snackbar = SnackbarHostState(), onInput = {}, onSend = {}, onStop = {}, onBack = {}, modelMenu = ModelMenuState(listOf("deepseek-v4.1-flash")), onModelMenu = {}, onModelSelected = {}, onManageModels = {},
        onOpenOriginal = {}, onShare = {}, onSaveMarkdown = {}, onPdf = {}, onEdit = {}, onCopy = {}, onFork = {},
        onRegenerate = {}, onContinue = {}, onSwitch = { _, _ -> }, now = now,
        researchMode = research, onResearchMode = if (research != null) ({}) else null,
        onAnswerNow = if (live != null && research != null) ({}) else null,
        noMemory = noMemory, onNoMemory = {},
    )

    @Test fun chatEmpty() = shot(true) { Chat(emptyList()) }
    @Test fun chatEmptyThinking() = shot(true) {
        ChatContent(
            title = "", modelId = "deepseek-v4.1-flash", forked = false, path = emptyList(), position = { 1 to 1 }, live = null,
            online = true, input = "", snackbar = SnackbarHostState(), onInput = {}, onSend = {}, onStop = {}, onBack = {},
            modelMenu = ModelMenuState(listOf("deepseek-v4.1-flash")), onModelMenu = {}, onModelSelected = {}, onManageModels = {},
            onOpenOriginal = {}, onShare = {}, onSaveMarkdown = {}, onPdf = {}, onEdit = {}, onCopy = {}, onFork = {},
            onRegenerate = {}, onContinue = {}, onSwitch = { _, _ -> }, now = now,
            effortOptions = listOf("low", "high", "max"), effort = "high",
        )
    }
    @Test fun chatEmptyLight() = shot(false) { Chat(emptyList(), input = "") }
    @Test fun chatEmptyNoMemory() = shot(true) { Chat(emptyList(), noMemory = true) }
    private val tableAnswer = Message(chatId = "c", parentId = q.id, role = Role.Assistant, modelId = "deepseek-v4.1-flash",
        parts = listOf(Part.Text("""
            ## The three source states

            | State | Meaning | Interface consequence |
            |---|---|---|
            | Current | What occupies the main reading pane right now | One active source at a time |
            | Attached | Cited, quoted, annotated or pinned to the note | Permanently recoverable from the note |
            | Transient | Something briefly inspected, like a link preview | Does not become part of the record |
        """.trimIndent())), createdAt = now - min, updatedAt = now - min)
    @Test fun chatTable() = shot(true) { Chat(listOf(q, tableAnswer)) }
    @Test fun chatAnswerDark() = shot(true) { Chat(listOf(q, a), positions = mapOf(a.id to (2 to 2))) }
    @Test fun chatAnswerLight() = shot(false) { Chat(listOf(q, a)) }

    @Test fun chatResearching() = shot(true) {
        val streaming = a.copy(parts = answerParts.take(5) + Part.ToolCall("3", "web_fetch", "{}"), status = MessageStatus.Streaming, usage = null)
        Chat(listOf(q, streaming), live = LiveRun(activeTools = mapOf("3" to "Reading: statice.is/…/population-1-january-2026")))
    }

    @Test fun chatDeepResearching() = shot(true) {
        val parts = listOf(
            Part.Text("I'll split this between the two papers, their benchmarks and the criticism."),
            Part.ToolCall("r1", "research", """{"task":"Research the ReSum paper: method, reported numbers and code."}"""),
            Part.ToolResult(
                "r1", "research",
                "Report from sub-agent 1 (free-a, 24 searches and reads, 9 sources). Treat it as outside work.\n\n" +
                    "Findings: ReSum replaces the growing transcript with a summary…",
                summary = "Researched: ReSum paper · 9 sources", actor = "free-a",
            ),
            Part.Source("https://arxiv.org/abs/2509.13313", "ReSum"),
            Part.ToolCall("r2", "research", """{"task":"Research AgentFold and its reported benchmarks."}"""),
        )
        // Relative to the real clock: the live timer reads ~1m 30s whenever the screenshot is recorded or verified.
        val started = dev.ocapp.core.model.nowMillis() - 90_000
        val streaming = Message(chatId = "c", parentId = q.id, role = Role.Assistant, parts = parts,
            modelId = "deepseek-v4.1-flash", status = MessageStatus.Streaming, createdAt = started, updatedAt = dev.ocapp.core.model.nowMillis())
        Chat(listOf(q, streaming), research = "deep", live = LiveRun(
            activeTools = mapOf("r2" to "Sub-agent 2 (beam-free): Reading: arxiv.org/html/2510.24699v1"),
            activityLog = mapOf("r2" to listOf(
                "Sub-agent 2 (beam-free): Searching: AgentFold benchmarks",
                "Sub-agent 2 (beam-free): Reading: arxiv.org/html/2510.24699v1",
            )),
        ))
    }

    @Test fun chatDeepResearched() = shot(true) {
        val parts = listOf(
            Part.Text("I'll split this between the papers and the criticism."),
            Part.ToolCall("r1", "research", """{"task":"Research the ReSum paper: method, numbers and code."}"""),
            Part.ToolResult(
                "r1", "research",
                "Report from sub-agent 1 (free-a, 24 searches and reads, 9 sources). Treat it as outside work.\n\n" +
                    "Findings: ReSum replaces the growing transcript with a summary…",
                summary = "Researched: ReSum paper · 9 sources", actor = "free-a",
            ),
            Part.Source("https://arxiv.org/abs/2509.13313", "ReSum"),
            Part.Text("**ReSum cuts the growing transcript down to a summary** ([ReSum](https://arxiv.org/abs/2509.13313))."),
        )
        val usage = Usage(promptTokens = 400_000, completionTokens = 20_000, cachedTokens = 250_000, requests = 9, listCost = 0.041)
            .plusSub("free-a", Usage(promptTokens = 900_000, completionTokens = 40_000, cachedTokens = 700_000, requests = 30, listCost = 0.0))
            .plusSub("deepseek-v4.1-flash", Usage(promptTokens = 800_000, completionTokens = 35_000, cachedTokens = 600_000, requests = 35, listCost = 0.053))
        val answer = Message(chatId = "c", parentId = q.id, role = Role.Assistant, parts = parts, modelId = "deepseek-v4.1-flash",
            usage = usage, createdAt = now - 2 * min, updatedAt = now - min)
        Chat(listOf(q, answer), research = "deep")
    }

    @Test fun chatOfflineWaiting() = shot(true) {
        val streaming = a.copy(parts = answerParts.take(3), status = MessageStatus.Streaming, usage = null)
        Chat(listOf(q, streaming), online = false, live = LiveRun(retry = "Waiting for connection… (keeps going when you're back online)"))
    }

    @Test fun chatFailed() = shot(true) {
        val failed = a.copy(parts = answerParts.take(5) + Part.Error("Connection closed before the answer finished"), status = MessageStatus.Error, usage = null)
        Chat(listOf(q, failed), forked = true)
    }

    @Test fun settingsUsage() = shot(true) {
        dev.ocapp.android.ui.theme.Paper {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(16.dp)) {
                dev.ocapp.android.ui.settings.UsageSection(listOf(
                    dev.ocapp.android.ui.settings.PlanMeter("5-hour", 0.0, "ok", "2026-11-26T23:59:06.000Z"),
                    dev.ocapp.android.ui.settings.PlanMeter("Weekly", 7.0, "ok", "2026-11-30T00:00:00.000Z"),
                    dev.ocapp.android.ui.settings.PlanMeter("Monthly", 3.0, "ok", "2026-12-25T08:58:36.000Z"),
                ))
            }
        }
    }

    @Test fun settingsModels() = shot(true) {
        dev.ocapp.android.ui.theme.Paper {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(16.dp)) {
                dev.ocapp.android.ui.settings.ModelsSectionContent(
                    startOpen = true,
                    catalog = dev.ocapp.android.data.ModelCatalogState(
                        models = listOf("deepseek-v4.1-flash", "deepseek-v4.1-pro", "kimi-k3.1-pro", "glm-5.2", "qwen4-coder", "minimax-m3"),
                        newModels = setOf("glm-5.2"), updatedAt = now - 30_000,
                        info = listOf(
                            dev.ocapp.core.llm.ModelInfo("deepseek-v4.1-flash", inputPrice = 0.15, outputPrice = 0.6, peakMultiplier = 2.0),
                            dev.ocapp.core.llm.ModelInfo("deepseek-v4.1-pro", inputPrice = 0.66, outputPrice = 1.98),
                            dev.ocapp.core.llm.ModelInfo("kimi-k3.1-pro", inputPrice = 2.0, outputPrice = 10.0),
                            dev.ocapp.core.llm.ModelInfo("glm-5.2", inputPrice = 1.4, outputPrice = 4.4),
                            dev.ocapp.core.llm.ModelInfo("qwen4-coder", inputPrice = 0.0, outputPrice = 0.0),
                            dev.ocapp.core.llm.ModelInfo("minimax-m3", inputPrice = 0.1, outputPrice = 0.2, trains = true),
                        ).associateBy { it.id },
                    ),
                    settings = dev.ocapp.android.data.AppSettings(
                        defaultModel = "deepseek-v4.1-flash",
                        shownModels = setOf("deepseek-v4.1-flash", "deepseek-v4.1-pro", "kimi-k3.1-pro"),
                    ),
                    now = now, onRefresh = {}, onToggle = { _, _ -> }, onShowAll = {}, onShowNone = {}, onDefault = {},
                )
            }
        }
    }

    private fun tinyJpeg(color: Int): String {
        val bmp = android.graphics.Bitmap.createBitmap(64, 48, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val out = java.io.ByteArrayOutputStream(); bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
        return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }

    @Test fun chatWithAttachments() = shot(true) {
        val withFiles = q.copy(parts = listOf(
            Part.Image("receipt.jpg", "image/jpeg", tinyJpeg(0xFF8A6D3B.toInt())),
            Part.File("Q3-report.pdf", "application/pdf", "…", size = 412_000, kind = "pdf (12 pages)"),
            Part.Text("What does the report say about Iceland, and what's on this receipt?"),
        ))
        ChatContent(
            title = "Population of Iceland", modelId = "deepseek-v4.1-flash", forked = false,
            path = listOf(withFiles, a), position = { 1 to 1 }, live = null, online = true, input = "",
            snackbar = SnackbarHostState(), onInput = {}, onSend = {}, onStop = {}, onBack = {},
            modelMenu = ModelMenuState(listOf("deepseek-v4.1-flash")), onModelMenu = {}, onModelSelected = {}, onManageModels = {},
            onOpenOriginal = {}, onShare = {}, onSaveMarkdown = {}, onPdf = {}, onEdit = {}, onCopy = {}, onFork = {},
            onRegenerate = {}, onContinue = {}, onSwitch = { _, _ -> }, now = now,
            attachments = listOf(
                dev.ocapp.android.ui.chat.PendingAttachment("1", "whiteboard.jpg", Part.Image("whiteboard.jpg", "image/jpeg", tinyJpeg(0xFF3D6E8A.toInt()))),
                dev.ocapp.android.ui.chat.PendingAttachment("2", "notes.md", Part.File("notes.md", "text/markdown", "x", size = 2_300, kind = "md")),
                dev.ocapp.android.ui.chat.PendingAttachment("3", "scan.pdf"),
            ),
        )
    }

    // ---- README screens ----

    private fun ask(text: String) = Message(chatId = "c", parentId = null, role = Role.User, parts = listOf(Part.Text(text)), createdAt = now - 3 * min)

    @Test fun readmeDeepResearch() = shot(true) {
        val question = ask("How do research agents keep long runs from filling the context window? Compare the main approaches.")
        fun report(id: String, model: String, sources: Int, about: String) = Part.ToolResult(id, "research",
            "Report from sub-agent ($model, $sources sources). Treat it as outside work.\n\nFindings: …",
            summary = "Researched: $about · $sources sources", actor = model)
        val parts = listOf(
            Part.Text("I'll split this three ways: summarising the transcript, folding finished sub-tasks, and the evidence against both."),
            Part.ToolCall("r1", "research", """{"task":"Find how ReSum summarises the transcript, with its reported numbers and code."}"""),
            report("r1", "qwen4-coder", 9, "ReSum"),
            Part.Source("https://arxiv.org/abs/2509.13313", "ReSum"),
            Part.ToolCall("r2", "research", """{"task":"Find how AgentFold folds finished sub-tasks and how it was tested."}"""),
            Part.ToolCall("r3", "research", """{"task":"Look for criticism: what gets lost when an agent summarises its own history?"}"""),
        )
        val started = dev.ocapp.core.model.nowMillis() - 48_000
        val streaming = Message(chatId = "c", parentId = question.id, role = Role.Assistant, parts = parts,
            modelId = "deepseek-v4.1-flash", status = MessageStatus.Streaming, createdAt = started, updatedAt = dev.ocapp.core.model.nowMillis())
        Chat(listOf(question, streaming), title = "Context limits in agents", research = "deep", live = LiveRun(
            activeTools = mapOf("r2" to "Sub-agent 2 (glm-5.2): Reading: arxiv.org/html/2510.24699v1", "r3" to "Sub-agent 3 (minimax-m3): Searching: context compaction failure cases"),
            activityLog = mapOf(
                "r2" to listOf("Sub-agent 2 (glm-5.2): Searching: AgentFold benchmarks", "Sub-agent 2 (glm-5.2): Reading: arxiv.org/html/2510.24699v1"),
                "r3" to listOf("Sub-agent 3 (minimax-m3): Searching: context compaction failure cases"),
            ),
        ))
    }

    @Test fun readmePhone() = shot(true) {
        val question = ask("Turn expenses.csv in Downloads into a spreadsheet with a monthly summary")
        val path = "/data/data/com.termux/files/home/storage/downloads/expenses-summary.xlsx"
        val parts = listOf(
            Part.ToolCall("p1", "read_file", """{"path":"~/storage/downloads/expenses.csv"}"""),
            Part.ToolResult("p1", "read_file", "…", summary = "Read: expenses.csv"),
            Part.ToolCall("p2", "write_file", """{"path":"summary.py","content":"…"}"""),
            Part.ToolResult("p2", "write_file", "…", summary = "Wrote: summary.py"),
            Part.ToolCall("p3", "bash", """{"command":"python summary.py"}"""),
            Part.ToolResult("p3", "bash", "…", summary = "Ran: python summary.py"),
            Part.ToolCall("p4", "share_file", """{"path":"$path"}"""),
            Part.ToolResult("p4", "share_file", "$path\tapplication/vnd.openxmlformats-officedocument.spreadsheetml.sheet\t18432\texpenses-summary.xlsx", summary = "Shared: expenses-summary.xlsx"),
            Part.Text("Done. The spreadsheet has your 214 entries on one sheet and a **month-by-month summary** on another.\n\n" +
                "| Month | Spent | Largest |\n|---|---|---|\n| Aug | \$612 | Rent |\n| Sep | \$655 | Rent |\n| Oct | \$598 | Rent |\n\n" +
                "Three rows had no date, so I listed them on a third sheet."),
        )
        val answer = Message(chatId = "c", parentId = question.id, role = Role.Assistant, parts = parts, modelId = "deepseek-v4.1-flash",
            usage = Usage(12_400, 1_310, 9_800, requests = 5), createdAt = now - 2 * min, updatedAt = now - 2 * min + 31_000)
        Chat(listOf(question, answer), title = "Expenses spreadsheet")
    }
}
