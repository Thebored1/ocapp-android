package dev.ocapp.core.memory

import dev.ocapp.core.model.nowMillis
import dev.ocapp.core.tools.Tool
import dev.ocapp.core.tools.ToolOutput
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The memory tools: read, write (create or replace), edit (one exact change) and delete entries.
 * The profile is addressed as "About you" (or "user" / "profile").
 */
object MemoryTools {
    const val READ = "memory_read"
    const val WRITE = "memory_write"
    const val EDIT = "memory_edit"
    const val DELETE = "memory_delete"
    const val ADD_PHOTO = "memory_add_photo"
    const val SPLIT = "memory_split"
    const val MOVE = "memory_move"
    val NAMES = setOf(READ, WRITE, EDIT, DELETE, SPLIT, MOVE)
    /** Characters of an entry shown per read; long files are read in slices. */
    const val READ_SLICE = 30_000

    /** Sub-entries of a big topic are titled "Topic / Part". */
    const val SUB_SEP = " / "
    fun parentOf(title: String): String? = title.substringBeforeLast(SUB_SEP, "").trim().takeIf { it.isNotEmpty() }

    /** Longest body an entry may have; past this the model is asked to condense. */
    const val MAX_BODY = 24_000
    const val MAX_PROFILE = 8_000

    /** All four (the chat's model); the background curator gets [forCurator]. */
    /**
     * With [photos]: entries can keep photos from the user's latest message ([latestPhotos]), and a
     * read attaches the entry's photos when [attachPhotos] (the model can see images).
     */
    fun all(
        repo: MemoryRepository, photos: PhotoStore? = null, latestPhotos: suspend () -> List<dev.ocapp.core.model.Part.Image> = { emptyList() },
        attachPhotos: Boolean = false,
    ): List<Tool> = listOfNotNull(Read(repo, photos.takeIf { attachPhotos }), Write(repo), Edit(repo), Delete(repo), photos?.let { AddPhoto(repo, it, latestPhotos) }, Split(repo), Move(repo))
    /**
     * The chat's model when the memory pass runs after each answer: it reads memory, forgets on
     * request and keeps a photo it's asked to; saving, editing, splitting and filing are the
     * pass's job (on the helper model), so the answer's model never spends its turn on upkeep.
     */
    fun forAnswer(
        repo: MemoryRepository, photos: PhotoStore? = null, latestPhotos: suspend () -> List<dev.ocapp.core.model.Part.Image> = { emptyList() },
        attachPhotos: Boolean = false,
    ): List<Tool> = listOfNotNull(Read(repo, photos.takeIf { attachPhotos }), Delete(repo), photos?.let { AddPhoto(repo, it, latestPhotos) })

    /** The memory pass: creating a topic needs evidence it's a lasting subject (see [Write]). */
    fun forCurator(
        repo: MemoryRepository, chats: dev.ocapp.core.data.ChatRepository? = null,
        photos: PhotoStore? = null, latestPhotos: suspend () -> List<dev.ocapp.core.model.Part.Image> = { emptyList() },
    ): List<Tool> = listOfNotNull(Read(repo), Write(repo, chats), Edit(repo, chats), photos?.let { AddPhoto(repo, it, latestPhotos) }, Split(repo), Move(repo))

    /** Keeps a photo from the user's latest message in an entry (stored privately, referenced in its text). */
    class AddPhoto(
        private val repo: MemoryRepository,
        private val photos: PhotoStore,
        private val latest: suspend () -> List<dev.ocapp.core.model.Part.Image>,
    ) : Tool {
        override val name = ADD_PHOTO
        override val budgeted get() = false
        override val description =
            "Keep a photo from the user's latest message in a memory entry: when they ask you to remember it, or it's reference material " +
                "for a subject they keep (a whiteboard, diagram, page, product shot). Not for one-off photos. The entry must exist; write it first."
        override val parameters = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("title") { put("type", "string"); put("description", TITLE) }
                putJsonObject("photo") { put("type", "integer"); put("minimum", 1); put("description", "Which photo of the latest message, counting from 1") }
                putJsonObject("caption") { put("type", "string"); put("description", "What it shows, in a few words (text-only models read only this)") }
            }
            putJsonArray("required") { add(JsonPrimitive("title")); add(JsonPrimitive("photo")); add(JsonPrimitive("caption")) }
            put("additionalProperties", false)
        }
        override fun activityLabel(args: JsonObject) = "Saving photo to memory: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty()
            val m = find(repo, title) ?: return notFound(repo, title)
            val images = latest()
            if (images.isEmpty()) return ToolOutput("The user's latest message has no photos.", isError = true, summary = "Memory: no photo")
            val n = (args["photo"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1
            val img = images.getOrNull(n - 1)
                ?: return ToolOutput("There are only ${images.size} photos in the latest message.", isError = true, summary = "Memory: no photo $n")
            val caption = args.str("caption").orEmpty().ifBlank { img.name }
            val id = dev.ocapp.core.model.newId()
            runCatching { photos.put(id, img.data) }.onFailure { e ->
                return ToolOutput("Couldn't store the photo: ${e.message}", isError = true, summary = "Memory: photo not saved")
            }
            val now = dev.ocapp.core.model.nowMillis()
            val base = if (m.isProfile && repo.memory(Memory.PROFILE_ID) == null) Memory.emptyProfile(now) else m
            repo.upsertMemory(base.copy(body = (base.body.trimEnd() + "\n\n" + Photos.ref(id, caption)).trim(), updatedAt = now, deletedAt = null))
            return ToolOutput("Saved the photo (\"$caption\") to ${m.title}.", summary = "Saved photo to memory: ${m.title}")
        }
    }

    private val PROFILE_NAMES = setOf("about you", "about the user", "user", "profile", "user profile", "the user", "me")

    fun isProfileTitle(title: String) = title.trim().lowercase().trim('"', '\'') in PROFILE_NAMES

    /** The entry called [title] (any case), or null. */
    internal suspend fun find(repo: MemoryRepository, title: String): Memory? {
        if (isProfileTitle(title)) return repo.profile()
        val t = title.trim().lowercase()
        return repo.memories().firstOrNull { !it.isProfile && it.title.trim().lowercase() == t }
    }

    private suspend fun notFound(repo: MemoryRepository, title: String): ToolOutput {
        val titles = repo.memories().filter { !it.isProfile }.map { it.title }
        return ToolOutput(
            "No memory called \"$title\". Topics: ${titles.joinToString().ifEmpty { "none yet" }}; the profile is \"${Memory.PROFILE_TITLE}\".",
            isError = true, summary = "Memory: no \"$title\"",
        )
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()

    private fun schema(vararg props: Triple<String, String, Boolean>) = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") { props.forEach { (n, d, _) -> putJsonObject(n) { put("type", "string"); put("description", d) } } }
        putJsonArray("required") { props.filter { it.third }.forEach { add(JsonPrimitive(it.first)) } }
        put("additionalProperties", false)
    }

    private const val TITLE = "Topic title, e.g. \"Mercury\", or \"About you\" for the user's profile"

    /** [photos] set: the entry's photos go to the model with the result (it can see images). */
    class Read(private val repo: MemoryRepository, private val photos: PhotoStore? = null) : Tool {
        override val name = READ
        override val budgeted get() = false
        override val description = "Read one memory entry: a topic or a file from the memory index, or \"About you\" (the user's profile). " +
            "Give a group's name instead to list everything filed in it (topics with summaries, sub-entries, files). " +
            "Long entries (big files) come in slices of about 30,000 characters; continue with the offset it gives."
        override val parameters = schema(Triple("title", TITLE, true), Triple("offset", "Character offset to start from, for the next slice of a long entry (default 0)", false))
        override fun activityLabel(args: JsonObject) = "Reading memory: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty()
            val m = find(repo, title) ?: run {
                // A group's name lists everything filed in it (the chat model's index shows groups only briefly).
                MemoryPrompt.group(repo.memories(), title)?.let { return ToolOutput(it, summary = "Memory group: $title") }
                return notFound(repo, title)
            }
            val total = m.body.length
            val start = (args.str("offset")?.toIntOrNull() ?: 0).coerceIn(0, total)
            val end = minOf(total, start + READ_SLICE)
            val body = m.body.substring(start, end).ifBlank { "(empty)" }
            val coverage = when {
                m.body.isBlank() -> "Coverage: 0% — this entry is empty; nothing about it is remembered."
                start == 0 && end >= total -> "Coverage: 100% (the whole entry, $total characters)."
                end >= total -> "Coverage: characters $start–$end of $total (the end)."
                else -> "Coverage: characters $start–$end of $total. Read on with offset=$end; don't answer about the part you haven't read."
            }
            val where = if (m.group.isNotBlank()) "Group: ${m.group}\n" else ""
            val what = if (m.kind == Memory.Kind.File) "A file the user attached, kept whole.\n" else ""
            val refs = Photos.refs(m.body)
            // Photos the model will see: fetched now, so the request can carry them.
            val shown = photos?.let { store -> refs.take(Photos.MAX_PER_READ).filter { (_, id) -> store.get(id) != null } }.orEmpty()
            val photoNote = when {
                refs.isEmpty() -> ""
                shown.isNotEmpty() -> "\n\nPhotos in this entry: ${shown.size} attached after this result (${shown.joinToString { "\"${it.first}\"" }})" +
                    (if (refs.size > shown.size) "; ${refs.size - shown.size} more not attached." else ".")
                else -> "\n\nThis entry has ${refs.size} photo${if (refs.size == 1) "" else "s"}; you see only the caption${if (refs.size == 1) "" else "s"}."
            }
            val subs = if (m.isProfile) emptyList() else repo.memories().filter { parentOf(it.title)?.equals(m.title, true) == true }
            val subNote = if (subs.isEmpty()) "" else "\n\nSub-entries (read the ones that matter): " + subs.joinToString { "\"${it.title}\"" + (it.summary.takeIf { s -> s.isNotBlank() }?.let { s -> " — $s" } ?: "") }
            return ToolOutput("# ${m.title}\n$where$what${m.summary.takeIf { it.isNotBlank() }?.let { "_${it}_\n" }.orEmpty()}\n$body\n\n$coverage$photoNote$subNote",
                summary = "Read memory: ${m.title}", photos = shown.map { it.second })
        }
    }

    /**
     * With [chats] set (the memory pass), a new topic needs evidence that it's a subject the user
     * keeps coming back to: they asked to remember it, or it came up in two chats, or in three
     * questions of one chat. Checked against the real chats, so one-off questions don't become topics.
     */
    class Write(private val repo: MemoryRepository, private val chats: dev.ocapp.core.data.ChatRepository? = null) : Tool {
        override val name = WRITE
        override val budgeted get() = false
        override val description =
            "Create a memory topic, or replace an entry's whole content (read it first so nothing is lost). Use \"About you\" for the " +
                "user's profile. Organize the content however reads best: bullets, short paragraphs, tables, headings."
        override val parameters = schema(
            Triple("title", TITLE, true),
            Triple("content", "The entry's full content in Markdown; replaces what was there", true),
            Triple("summary", "One line saying what this entry holds (shown in the memory index)", false),
            Triple("group", "The group to file it in: an existing one from the index, or a new short name for a new area. Needed for a new topic.", false),
        ).let { base ->
            if (chats == null) base else JsonObject(base + ("properties" to JsonObject((base["properties"] as JsonObject) + mapOf(
                "user_asked" to buildJsonObject { put("type", "boolean"); put("description", "New topic only: true if the user asked you to remember this") },
                "quote" to buildJsonObject { put("type", "string"); put("description", QUOTE_HELP) },
                "seen_in" to buildJsonObject {
                    put("type", "array"); putJsonObject("items") { put("type", "string") }
                    put("description", "New topic only: titles of the chats where this subject came up (find them with chat_search)")
                },
            ))))
        }
        override fun activityLabel(args: JsonObject) = "Saving to memory: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty()
            val content = args.str("content").orEmpty()
            if (title.isEmpty()) return ToolOutput("Give the entry a title.", isError = true, summary = "Memory: no title")
            val existing = find(repo, title)
            val profile = existing?.isProfile == true || isProfileTitle(title)
            if (existing?.kind == Memory.Kind.File) return ToolOutput("\"${existing.title}\" is a file the user attached; it's kept as it is. " +
                "To file it elsewhere or rename it use $MOVE; write what you learned from it into a topic.", isError = true, summary = "Memory: files aren't rewritten")
            if (title.split(SUB_SEP).size > 2) return ToolOutput("Sub-entries go one level deep: \"Topic / Part\". Use \"${title.substringBefore(SUB_SEP)}$SUB_SEP${title.substringAfterLast(SUB_SEP)}\".",
                isError = true, summary = "Memory: too deep")
            val parent = parentOf(title)?.let { find(repo, it) }
            val isSplitOfExisting = parent != null
            val group = args.str("group")?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
                ?: existing?.group?.takeIf { it.isNotBlank() } ?: parent?.group?.takeIf { it.isNotBlank() }
            val core = title.equals(Memory.CORE_TITLE, ignoreCase = true)
            if (core && content.length > Memory.MAX_CORE) return coreTooLong(content.length)
            if (existing == null && !profile && !core && !isSplitOfExisting && chats != null) refuseNewTopic(chats, args)?.let { return it }
            if (profile && chats != null) refuseProfileChange(chats, args)?.let { return it }
            val max = if (profile) MAX_PROFILE else MAX_BODY
            if (content.length > max) return if (profile) ToolOutput(
                "That's ${content.length} characters; the profile holds at most $max. Condense it (merge repeats, drop what no longer matters) and write again.",
                isError = true, summary = "Memory: too long")
                else ToolOutput(splitHelp(title, existing?.body ?: content, content.length), isError = true, summary = "Memory: full, split it")
            val now = nowMillis()
            val m = (existing ?: if (profile) Memory.emptyProfile(now) else Memory(title = title.take(80), createdAt = now))
                .copy(body = content, summary = args.str("summary")?.take(160) ?: existing?.summary.orEmpty(), group = if (profile) "" else if (core) "Core" else group.orEmpty(), updatedAt = now, deletedAt = null)
            repo.upsertMemory(m)
            val verb = if (existing == null || (existing.isProfile && existing.body.isBlank())) "Saved to memory" else "Updated memory"
            val unfiled = if (!profile && m.group.isBlank()) " It isn't in a group yet: file it with $MOVE." else ""
            return ToolOutput("$verb: ${m.title} (${content.length} characters).$unfiled", summary = "$verb: ${m.title}")
        }
    }

    private fun coreTooLong(n: Int) = ToolOutput(
        "\"${Memory.CORE_TITLE}\" holds at most ${Memory.MAX_CORE} characters (it goes into every request): that's $n. " +
            "Keep one short line per rule and leave the reasoning in the project's topic; drop a rule only if the user dropped it.",
        isError = true, summary = "Memory: core invariants too long")

    private const val QUOTE_HELP = "Changing the profile (\"About you\") only: the user's own words this change rests on, copied exactly " +
        "from one of their messages, where they talk about themselves or how they want answers"

    private val PERSONAL = Regex("""\b(i|i'm|im|i've|i'd|i'll|my|me|mine|myself|we|our|us|you|your|yours)\b""", RegexOption.IGNORE_CASE)

    private fun norm(s: String) = s.lowercase().replace(Regex("[\"'“”‘’`*_]"), "").replace(Regex("\\s+"), " ").trim()

    /**
     * The profile is about the user, so the memory pass may change it only on the user's own words:
     * a quote copied from one of their messages, in which they talk about themselves or how they want
     * answers. A question about something else ("how far is Mercury from the Sun?") is no ground for it.
     */
    private suspend fun refuseProfileChange(chats: dev.ocapp.core.data.ChatRepository, args: JsonObject): ToolOutput? {
        val quote = (args["quote"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val q = norm(quote)
        val why = when {
            q.split(' ').size < 3 -> "Give the user's own words (at least a few) that this change rests on, in quote."
            !PERSONAL.containsMatchIn(q) -> "That quote isn't the user talking about themselves or how they want answers, so it's no ground for the profile."
            else -> {
                val said = chats.chats().filter { it.deletedAt == null }.any { c ->
                    chats.messages(c.id).any { it.role == dev.ocapp.core.model.Role.User && q in norm(it.text) }
                }
                if (said) return null
                "That quote isn't in the user's messages: copy their words exactly."
            }
        }
        return ToolOutput("Not saved: $why If nothing the user said about themselves supports it, leave the profile as it is.",
            isError = true, summary = "Memory: profile unchanged (no quote)")
    }

    /** Why a new topic isn't justified, or null when the evidence holds up against the real chats. */
    private suspend fun refuseNewTopic(chats: dev.ocapp.core.data.ChatRepository, args: JsonObject): ToolOutput? {
        if ((args["user_asked"] as? JsonPrimitive)?.contentOrNull == "true") return null
        val named = (args["seen_in"] as? kotlinx.serialization.json.JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.trim('"') }.filter { it.isNotEmpty() }
        val all = chats.chats().filter { it.deletedAt == null }
        val found = named.mapNotNull { n -> all.firstOrNull { it.title.equals(n, ignoreCase = true) } }.distinctBy { it.id }
        val questions = found.maxOfOrNull { c ->
            dev.ocapp.core.tree.MessageTree(chats.messages(c.id)).let { t -> t.pathTo(c.activeLeafId?.takeIf { t[it] != null } ?: t.newestLeaf()?.id) }
                .count { it.role == dev.ocapp.core.model.Role.User }
        } ?: 0
        if (found.size >= 2 || questions >= 3) return null
        return ToolOutput(
            "Not saved: a new topic needs a subject the user keeps coming back to. Either they asked you to remember it (user_asked), " +
                "or it came up in at least two chats, or in three questions of one chat (seen_in, with chat titles from chat_search). " +
                (if (named.isEmpty()) "You gave no evidence. " else "Found ${found.size} of the chats you named, with at most $questions question(s) in one. ") +
                "If it's a one-off, save nothing; if it belongs to an existing topic, add it there.",
            isError = true, summary = "Memory: no new topic (one-off)",
        )
    }

    class Edit(private val repo: MemoryRepository, private val chats: dev.ocapp.core.data.ChatRepository? = null) : Tool {
        override val name = EDIT
        override val budgeted get() = false
        override val description =
            "Change one passage of a memory entry: the exact text to find (it must occur once) and what to put instead. " +
                "To add, find a nearby line and replace it with itself plus the new text. Cheaper than rewriting a long entry."
        override val parameters = schema(
            Triple("title", TITLE, true),
            Triple("find", "Exact text currently in the entry (must occur once)", true),
            Triple("replace", "The new text (empty string removes the passage)", true),
        ).let { base ->
            if (chats == null) base else JsonObject(base + ("properties" to JsonObject((base["properties"] as JsonObject) +
                ("quote" to buildJsonObject { put("type", "string"); put("description", QUOTE_HELP) }))))
        }
        override fun activityLabel(args: JsonObject) = "Updating memory: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty()
            val m = find(repo, title) ?: return notFound(repo, title)
            if (m.kind == Memory.Kind.File) return ToolOutput("\"${m.title}\" is a file the user attached; it's kept as it is.", isError = true, summary = "Memory: files aren't edited")
            if (m.isProfile && chats != null) refuseProfileChange(chats, args)?.let { return it }
            val find = (args["find"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val replace = (args["replace"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (find.isEmpty()) return ToolOutput("Pass the exact text to find.", isError = true, summary = "Memory: nothing to find")
            val at = m.body.indexOf(find)
            if (at < 0) return ToolOutput("That text isn't in \"${m.title}\". Read the entry and copy the passage exactly.", isError = true, summary = "Memory: text not found")
            if (m.body.indexOf(find, at + 1) >= 0) return ToolOutput("That text occurs more than once in \"${m.title}\"; include more of the surrounding text.", isError = true, summary = "Memory: ambiguous edit")
            val body = m.body.replaceRange(at, at + find.length, replace)
            if (m.isCore && body.length > Memory.MAX_CORE) return coreTooLong(body.length)
            if (body.length > (if (m.isProfile) MAX_PROFILE else MAX_BODY)) return if (m.isProfile)
                ToolOutput("The profile would get too long; condense it with $WRITE.", isError = true, summary = "Memory: too long")
                else ToolOutput(splitHelp(m.title, m.body, body.length), isError = true, summary = "Memory: full, split it")
            repo.upsertMemory(m.copy(body = body, updatedAt = nowMillis()))
            return ToolOutput("Updated memory: ${m.title}.", summary = "Updated memory: ${m.title}")
        }
    }

    class Delete(private val repo: MemoryRepository) : Tool {
        override val name = DELETE
        override val budgeted get() = false
        override val description = "Delete a memory topic, or clear the profile (\"About you\"). Only when the user asks you to forget it."
        override val parameters = schema(Triple("title", TITLE, true))
        override fun activityLabel(args: JsonObject) = "Forgetting: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty()
            val m = find(repo, title) ?: return notFound(repo, title)
            val now = nowMillis()
            repo.upsertMemory(if (m.isProfile) m.copy(body = "", updatedAt = now) else m.copy(deletedAt = now, updatedAt = now))
            return ToolOutput("Forgot: ${m.title}.", summary = "Forgot: ${m.title}")
        }
    }

    /** "## Heading" sections of an entry with their sizes, biggest first. */
    internal fun sections(body: String): List<Pair<String, String>> {
        val heads = Regex("""(?m)^##\s+(.+?)\s*$""").findAll(body).toList()
        return heads.mapIndexed { i, h ->
            val end = heads.getOrNull(i + 1)?.range?.first ?: body.length
            h.groupValues[1] to body.substring(h.range.first, end)
        }
    }

    /** What to do when a topic is full: move a section into a sub-entry. */
    internal fun splitHelp(title: String, body: String, wouldBe: Int): String {
        val secs = sections(body).filter { !it.second.contains("Moved to \"") }.sortedByDescending { it.second.length }
        return "\"$title\" is full (that would be $wouldBe characters; the cap is $MAX_BODY). Don't condense it: split it. " +
            if (secs.isNotEmpty()) "Move its biggest section into a sub-entry with $SPLIT (title \"$title\", section = the heading), then make your change " +
                "in whichever entry it belongs to. Sections: " + secs.take(8).joinToString { "\"${it.first}\" (${it.second.length})" } + "."
            else "It has no ## sections to move. Rewrite it with $WRITE as an overview, moving the detail of each part into sub-entries titled " +
                "\"$title / <part>\" (create them with $WRITE first, so nothing is lost)."
    }

    /**
     * Moves one "## Heading" section of a topic into its own sub-entry, "Topic / Heading", leaving a
     * pointer behind. Deterministic, so nothing is lost or rewritten on the way.
     */
    class Split(private val repo: MemoryRepository) : Tool {
        override val name = SPLIT
        override val budgeted get() = false
        override val description =
            "Move one ## section of a big memory topic into its own sub-entry titled \"Topic / Section\" (created, or added to if it exists). " +
                "The topic keeps a one-line pointer. Use it when a topic is full, or a section has grown into a subject of its own."
        override val parameters = schema(
            Triple("title", "The topic to split, e.g. \"Mercury\"", true),
            Triple("section", "The heading of the ## section to move, exactly as written", true),
            Triple("name", "Name for the sub-entry's part (default: the heading)", false),
        )
        override fun activityLabel(args: JsonObject) = "Splitting memory: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty()
            val m = find(repo, title) ?: return notFound(repo, title)
            if (m.isProfile) return ToolOutput("The profile can't be split; condense it instead.", isError = true, summary = "Memory: can't split profile")
            val want = args.str("section").orEmpty().trim().removePrefix("#").trim()
            val secs = sections(m.body)
            val sec = secs.firstOrNull { it.first.equals(want, true) }
                ?: return ToolOutput("No section \"$want\" in \"${m.title}\". Sections: " + secs.joinToString { "\"${it.first}\"" }.ifEmpty { "none" } + ".",
                    isError = true, summary = "Memory: no section \"$want\"")
            val part = args.str("name")?.takeIf { it.isNotBlank() } ?: sec.first
            // One level deep: a sub-entry's section becomes a sibling under the same topic.
            val subTitle = "${m.title.substringBefore(SUB_SEP)}$SUB_SEP$part".take(80)
            val text = sec.second.substringAfter('\n', "").trim()
            if (text.isEmpty()) return ToolOutput("That section is empty.", isError = true, summary = "Memory: empty section")
            val now = nowMillis()
            val existing = find(repo, subTitle)
            val newBody = existing?.body?.trimEnd()?.let { "$it\n\n$text" } ?: text
            if (newBody.length > MAX_BODY) return ToolOutput("\"$subTitle\" would be too long; pick a smaller section or another name.", isError = true, summary = "Memory: sub-entry full")
            repo.upsertMemory((existing ?: Memory(title = subTitle, group = m.group, createdAt = now)).copy(
                body = newBody, summary = existing?.summary?.takeIf { it.isNotBlank() } ?: "Part of ${m.title}: ${sec.first}", updatedAt = now, deletedAt = null))
            val pointer = "## ${sec.first}\nMoved to \"$subTitle\".\n\n"
            repo.upsertMemory(m.copy(body = m.body.replaceFirst(sec.second, pointer).trimEnd(), updatedAt = now))
            return ToolOutput("Moved \"${sec.first}\" (${text.length} characters) from ${m.title} into \"$subTitle\". ${m.title} is now ${m.body.length - sec.second.length + pointer.length} characters.",
                summary = "Split memory: $subTitle")
        }
    }

    /** Files an entry in a group and/or renames it; a topic's sub-entries go with it. */
    class Move(private val repo: MemoryRepository) : Tool {
        override val name = MOVE
        override val budgeted get() = false
        override val description = "File a memory topic or file in a group (existing or new), and/or rename it. A topic's sub-entries move and rename with it. " +
            "Use it to file new files, fix misfiled entries, and rename or merge groups (move every entry of one group into the other)."
        override val parameters = schema(
            Triple("title", TITLE, true),
            Triple("group", "The group to put it in", false),
            Triple("new_title", "A new title (optional)", false),
        )
        override fun activityLabel(args: JsonObject) = "Filing memory: ${args.str("title").orEmpty()}"
        override suspend fun execute(args: JsonObject): ToolOutput {
            val title = args.str("title").orEmpty()
            val m = find(repo, title) ?: return notFound(repo, title)
            if (m.isProfile) return ToolOutput("The profile isn't filed in a group.", isError = true, summary = "Memory: profile")
            val group = args.str("group")?.trim()?.take(40)?.takeIf { it.isNotEmpty() } ?: m.group
            val newTitle = args.str("new_title")?.trim()?.take(80)?.takeIf { it.isNotEmpty() && it != m.title } ?: m.title
            if (newTitle != m.title && find(repo, newTitle) != null) return ToolOutput("There's already an entry called \"$newTitle\".", isError = true, summary = "Memory: title taken")
            if (newTitle.split(SUB_SEP).size > 2) return ToolOutput("Sub-entries go one level deep: \"Topic / Part\".", isError = true, summary = "Memory: too deep")
            val now = nowMillis()
            repo.upsertMemory(m.copy(title = newTitle, group = group, updatedAt = now))
            var moved = 0
            if (m.kind == Memory.Kind.Topic && parentOf(m.title) == null) repo.memories()
                .filter { parentOf(it.title)?.equals(m.title, true) == true }
                .forEach { sub -> moved++; repo.upsertMemory(sub.copy(title = newTitle + SUB_SEP + sub.title.substringAfter(SUB_SEP), group = group, updatedAt = now)) }
            val did = listOfNotNull(if (group != m.group) "filed in \"$group\"" else null, if (newTitle != m.title) "renamed to \"$newTitle\"" else null)
                .ifEmpty { listOf("unchanged") }.joinToString(", ")
            return ToolOutput("\"${m.title}\": $did" + (if (moved > 0) " (with its $moved sub-entries)." else "."), summary = "Filed memory: $newTitle")
        }
    }
}

/** The memory section of the system prompt: the profile in full and the index of topics. */
object MemoryPrompt {
    /** The profile's "## How to answer" section (the user's standing answer preferences), if any. */
    fun howToAnswer(memories: List<Memory>): String? {
        val body = memories.firstOrNull { it.isProfile }?.body ?: return null
        val m = Regex("""(?ms)^##\s*How to answer\s*$(.*?)(?=^##\s|\z)""").find(body) ?: return null
        return m.groupValues[1].trim().takeIf { it.isNotEmpty() && it != "(nothing yet)" }
    }

    /** Goes last in the system prompt so it wins over general style rules. */
    fun answerPreferences(memories: List<Memory>): String? = howToAnswer(memories)?.let {
        "# How this user wants answers (from memory)\nFollow this in this answer. It overrides the style and length rules above wherever they differ.\n\n$it"
    }

    private const val MAX_INDEX = 80

    fun section(memories: List<Memory>, curatorRuns: Boolean): String {
        return buildString {
            append("# Memory\n")
            append("You share a memory with this user across all chats: their profile (\"${Memory.PROFILE_TITLE}\") and topics. ")
            append("A big topic can have sub-entries titled \"Topic / Part\"; reading the topic lists them, and you read the ones that matter. ")
            append("Use it to pick up where earlier chats left off and to fit answers to them, without reciting it back. ")
            append("Memory is filed in groups; the index below shows each group with its main topics. Read a group by its name with ${MemoryTools.READ} to see everything in it: summaries, sub-entries and the files the user attached (kept whole: read a file with ${MemoryTools.READ} when the question touches it, not from memory of it). ")
            append("Before answering about a subject that has a topic below, read it with ${MemoryTools.READ}; if the subject fits a group but you don't see its topic, read the group. ")
            append("If the user refers to something from an earlier chat that memory doesn't cover, look it up with ${ChatTools.SEARCH} and ${ChatTools.READ} instead of guessing. ")
            if (curatorRuns) append("Memory is updated in the background right after each answer: you only read it (and delete an entry when the user asks you to forget it). When the user asks you to remember or change something, say briefly that it will be saved; don't reorganise memory yourself. ")
            else append("Save what's worth keeping (lasting facts about the user, where a subject has got to) with ${MemoryTools.WRITE} / ${MemoryTools.EDIT}. ")
            append("Entries can hold photos, written as ![caption](photo:id): reading the entry shows them to you if you can see images, else just the caption; keep one from the user's latest message with ${MemoryTools.ADD_PHOTO} when they ask. ")
            append("Never store passwords, keys, ID or account numbers.\n\n")
            append("Keep memory and your own view apart in answers: right after anything you take from memory, write (memory: <entry title>), e.g. \"you dropped per-seat pricing (memory: Mercury)\". ")
            append("The tag is the entry's exact title from the list below (\"${Memory.PROFILE_TITLE}\" for the profile), and it covers only what that entry actually says: a conclusion you draw from it is your own view, untagged. ")
            append("Tag every remembered claim, not just the first: in a list of remembered points each point gets its own tag, and a sentence that combines two remembered facts gets a tag after each. ")
            append("Anything without that tag or a cited source is your own view; when it matters, say so (\"my read:\"). Never pass off a guess as something remembered, or a memory as something you just checked. ")
            append("Memory can be out of date: if the user says something that contradicts it, the user wins. ")
            append("Preferences in the profile (answer length, format, tone, how to teach) apply to every answer, like the user's own instructions. ")
            append("An entry that only shares a word with the question but is about something else (the user's product \"Mercury\" vs Mercury the planet) doesn't apply: leave it out entirely. Don't mention it, not even to say it's unrelated. ")
            append("The \"Candid take\" part of the profile is an earlier model's opinion of the user, not something they said: treat it as a hypothesis.\n\n")
            append(brief(memories))
        }.trimEnd()
    }

    /** Topics and files in the index, by group: most recently updated group first, unfiled last. */
    private fun grouped(memories: List<Memory>): List<Pair<String, List<Memory>>> =
        memories.filter { !it.isProfile && !it.isCore && (it.kind == Memory.Kind.Topic || it.kind == Memory.Kind.File) }
            .groupBy { it.group.trim() }.toList()
            .sortedWith(compareBy<Pair<String, List<Memory>>> { it.first.isEmpty() }.thenByDescending { g -> g.second.maxOf { it.updatedAt } })

    private fun topicsOf(items: List<Memory>) = items.filter { it.kind == Memory.Kind.Topic }
        .sortedWith(compareBy<Memory> { it.title.substringBefore(MemoryTools.SUB_SEP).lowercase() }.thenBy { it.title.contains(MemoryTools.SUB_SEP) })

    private fun groupName(g: String) = g.ifEmpty { "Not filed yet" }

    /** One group in full: topics with summaries and dates, sub-entries, files. */
    private fun StringBuilder.groupBlock(group: String, items: List<Memory>, limit: Int = Int.MAX_VALUE): Int {
        append("\n### ").append(groupName(group)).append("\n")
        var shown = 0
        for (t in topicsOf(items)) {
            if (shown >= limit) break
            shown++
            append(if (t.title.contains(MemoryTools.SUB_SEP)) "  - " else "- ").append(t.title)
            if (t.summary.isNotBlank()) append(" — ").append(t.summary.trim())
            append(" (updated ").append(day(t.updatedAt)).append(")\n")
        }
        val files = items.filter { it.kind == Memory.Kind.File }.sortedByDescending { it.updatedAt }
        if (files.isNotEmpty()) append("- Files: ").append(files.take(12).joinToString("; ") { "\"${it.title}\"" + (it.summary.substringBefore(" · attached").takeIf { s -> s.isNotBlank() }?.let { s -> " ($s)" } ?: "") })
            .append(if (files.size > 12) "; … ${files.size - 12} more" else "").append("\n")
        return shown
    }

    /** The profile in full and the full index (for the memory pass, which files and edits entries). */
    fun contents(memories: List<Memory>): String = buildString {
        val profile = memories.firstOrNull { it.isProfile }?.body?.trim().orEmpty()
        append("## ${Memory.PROFILE_TITLE}\n")
        append(profile.ifEmpty { "(nothing yet)" }).append("\n\n")
        coreBlock(memories)
        append("## Memory by group\n")
        val groups = grouped(memories)
        if (groups.isEmpty()) { append("(nothing yet)\n"); return@buildString }
        var shown = 0
        for ((group, items) in groups) {
            if (shown >= MAX_INDEX) break
            shown += groupBlock(group, items, MAX_INDEX - shown)
        }
        if (shown >= MAX_INDEX) append("- … more entries (read them by title)\n")
    }.trimEnd()

    /**
     * The profile in full and a short index for the chat model: each group with its main topics'
     * titles only (no summaries, sub-entries or file lists). Reading a group by name shows the rest.
     */
    fun brief(memories: List<Memory>): String = buildString {
        val profile = memories.firstOrNull { it.isProfile }?.body?.trim().orEmpty()
        append("## ${Memory.PROFILE_TITLE}\n")
        append(profile.ifEmpty { "(nothing yet)" }).append("\n\n")
        coreBlock(memories)
        append("## Memory by group\n")
        val groups = grouped(memories)
        if (groups.isEmpty()) { append("(nothing yet)\n"); return@buildString }
        for ((group, items) in groups) {
            val main = topicsOf(items).filter { !it.title.contains(MemoryTools.SUB_SEP) }.map { it.title }
            val files = items.count { it.kind == Memory.Kind.File }
            append("- ").append(groupName(group)).append(": ")
            append(main.take(15).joinToString(", ").ifEmpty { "no topics" })
            if (main.size > 15) append(", … ${main.size - 15} more")
            if (files > 0) append(" (+").append(files).append(if (files == 1) " file)" else " files)")
            append("\n")
        }
    }.trimEnd()

    /** The core invariants in full, right after the profile (they're never left to a lookup). */
    private fun StringBuilder.coreBlock(memories: List<Memory>) {
        val core = memories.firstOrNull { it.isCore }?.body?.trim()?.takeIf { it.isNotEmpty() } ?: return
        append("## ${Memory.CORE_TITLE}\n")
        append("Hard rules the user locked. Check every design, schema, plan or code review against them before answering; flag any conflict first.\n")
        append(core.take(Memory.MAX_CORE)).append("\n\n")
    }

    /** Everything filed in group [name] (case-insensitive), or null if there's no such group. */
    fun group(memories: List<Memory>, name: String): String? {
        val want = name.trim().lowercase()
        val (group, items) = grouped(memories).firstOrNull { groupName(it.first).lowercase() == want } ?: return null
        return buildString { groupBlock(group, items) }.trim()
    }

    /** "2026-11-27". */
    fun day(millis: Long): String = kotlin.time.Instant.fromEpochMilliseconds(millis).toString().take(10)
}
