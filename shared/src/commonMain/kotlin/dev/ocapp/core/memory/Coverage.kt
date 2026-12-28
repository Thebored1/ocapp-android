package dev.ocapp.core.memory

import dev.ocapp.core.data.ChatSearch
import dev.ocapp.core.model.Message
import dev.ocapp.core.model.MessageStatus
import dev.ocapp.core.model.Role

/** One question or final answer of a chat, numbered by turn. */
internal data class Turn(val n: Int, val question: Boolean, val text: String) {
    /** What of this turn is shown: all of it, or its first [max] characters. */
    /** [chars]: how much of the turn's own text is in [text] (the cut marker doesn't count). */
    data class Shown(val turn: Turn, val text: String, val chars: Int)

    fun show(max: Int): Shown = if (text.length <= max) Shown(this, text, text.length)
        else Shown(this, text.take(max) + " […cut: ${text.length - max} more characters]", max)

    val label get() = if (question) "question $n" else "answer $n"

    companion object {
        fun of(path: List<Message>): List<Turn> {
            var n = 0
            return path.mapNotNull { m ->
                when {
                    m.role == Role.User -> { n++; Turn(n, true, m.text) }
                    m.role == Role.Assistant && m.status == MessageStatus.Complete -> Turn(n, false, ChatSearch.visibleText(m))
                    else -> null
                }
            }
        }
    }
}

/**
 * How much of something a model actually saw. Every read that can be partial says so, so "you
 * read 0% of this" is a result the model sees, never a silent trim.
 */
data class Coverage(val shown: Int, val total: Int, val gaps: List<String>) {
    val percent: Int get() = if (total <= 0) 0 else ((shown.toLong() * 100) / total).toInt().coerceIn(0, 100)
    val complete: Boolean get() = total > 0 && shown >= total

    /** The line the model sees, e.g. "Coverage: 37% — …". [readHint] says how to read the rest. */
    fun line(readHint: String): String = when {
        total <= 0 -> "Coverage: 0% — there was nothing to read. Don't write or claim anything about it."
        complete -> "Coverage: 100% (all ${fmt(total)} characters)."
        shown == 0 -> "Coverage: 0% — none of the ${fmt(total)} characters were read. Don't write or claim anything about them. $readHint"
        else -> "Coverage: $percent% — you saw ${fmt(shown)} of ${fmt(total)} characters. Not seen: ${gaps.joinToString("; ")}. " +
            "Don't write or claim anything about what you didn't see. $readHint"
    }

    companion object {
        internal fun of(all: List<Turn>, shown: List<Turn.Shown>): Coverage {
            val byTurn = shown.groupBy { it.turn }
            val gaps = ArrayList<String>()
            var missing = ArrayList<Turn>()
            fun flush() {
                if (missing.isEmpty()) return
                gaps += if (missing.size == 1) "${missing[0].label} (${fmt(missing[0].text.length)} characters)"
                    else "${missing.size} turns, ${missing.first().label} to ${missing.last().label} (${fmt(missing.sumOf { it.text.length })} characters)"
                missing = ArrayList()
            }
            for (t in all) {
                val s = byTurn[t]?.maxOf { it.chars } ?: 0
                when {
                    s == 0 -> missing += t
                    s < t.text.length -> { flush(); gaps += "the rest of ${t.label} after its first ${fmt(s)} characters" }
                    else -> flush()
                }
            }
            flush()
            return Coverage(all.sumOf { t -> minOf(byTurn[t]?.maxOf { it.chars } ?: 0, t.text.length) }, all.sumOf { it.text.length }, gaps)
        }

        fun fmt(n: Int): String = n.toString().reversed().chunked(3).joinToString(",").reversed()
    }
}
