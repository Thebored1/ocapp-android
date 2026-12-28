package dev.ocapp.core.memory

/**
 * "(memory: X)" in an answer is a claim that entry X exists and says this. After each answer the
 * tags are checked against memory: a tag that clearly means an entry is set to its exact title
 * ("your profile" → "About you", "Mercury for the core definition" → "Mercury"); one that names no
 * entry becomes "(not in memory: X)", so a made-up source never reads as remembered.
 */
object MemoryTags {
    val TAG = Regex("""\(memory:\s*([^)\n]{1,120})\)""", RegexOption.IGNORE_CASE)
    private val PROFILE_HINTS = listOf("profile", "about you", "facts", "candid take", "how to answer", "about the user")

    /** The entry [tag] refers to, or null if none. */
    fun resolve(tag: String, titles: List<String>): String? {
        val t = tag.trim().trim('"', '\'', '“', '”').removePrefix("your ").removePrefix("the ").trim()
        val lower = t.lowercase()
        titles.firstOrNull { it.equals(t, ignoreCase = true) }?.let { return it }
        if (MemoryTools.isProfileTitle(t) || PROFILE_HINTS.any { lower.startsWith(it) || lower == it }) return Memory.PROFILE_TITLE
        // "Mercury for the core definition", "Mercury — pricing": the longest title it starts with.
        return titles.filter { lower.startsWith(it.lowercase()) && lower.getOrNull(it.length)?.let { c -> !c.isLetterOrDigit() } != false }
            .maxByOrNull { it.length }
    }

    /** [text] with every tag set to a real entry's exact title, or marked as not in memory. */
    fun fix(text: String, titles: List<String>): String = text.replace(TAG) { m ->
        m.groupValues[1].split(Regex("[;,]| and ")).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ") { part ->
            resolve(part, titles)?.let { "(memory: $it)" } ?: "(not in memory: $part)"
        }
    }
}
