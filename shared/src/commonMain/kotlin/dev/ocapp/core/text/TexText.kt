package dev.ocapp.core.text

/**
 * LaTeX maths in an answer ($…$, $$…$$, \(…\), \[…\]) turned into plain Unicode text
 * (\frac{1}{2\sqrt{x}} → 1/(2√x), x^{2} → x², \to → →). The Markdown renderer has no maths and
 * shows those blocks as nothing at all; this keeps them readable. Code blocks and code spans are
 * left alone, and a lone "$5" stays money.
 */
object TexText {

    /** The whole answer: only the maths outside code is rewritten. */
    fun readable(markdown: String): String {
        if ('$' !in markdown && "\\(" !in markdown && "\\[" !in markdown) return markdown
        val out = StringBuilder()
        // Fenced code blocks stay as they are.
        val fence = Regex("(?m)^ {0,3}(```|~~~).*$")
        var i = 0
        var inFence = false
        for (m in fence.findAll(markdown)) {
            val chunk = markdown.substring(i, m.range.first)
            out.append(if (inFence) chunk else prose(chunk))
            out.append(m.value)
            inFence = !inFence
            i = m.range.last + 1
        }
        val rest = markdown.substring(i)
        out.append(if (inFence) rest else prose(rest))
        return out.toString()
    }

    /** A piece of an answer: Markdown text, or one display formula ($$…$$ or \[…\]) to typeset. */
    sealed interface Segment {
        data class Text(val markdown: String) : Segment
        data class Math(val tex: String) : Segment
    }

    /**
     * The answer cut at its display formulas (outside code blocks), so they can be drawn typeset
     * between the Markdown parts. No display maths = one Text segment.
     */
    fun segments(markdown: String): List<Segment> {
        if ("$$" !in markdown && "\\[" !in markdown) return listOf(Segment.Text(markdown))
        val out = ArrayList<Segment>()
        val text = StringBuilder()
        fun flush() { if (text.isNotBlank()) out += Segment.Text(text.toString()); text.clear() }
        val fence = Regex("(?m)^ {0,3}(```|~~~).*$")
        var i = 0
        var inFence = false
        fun prosePart(chunk: String) {
            var j = 0
            for (m in DISPLAY.findAll(chunk)) {
                text.append(chunk, j, m.range.first)
                val tex = m.groupValues[1].ifEmpty { m.groupValues[2] }.trim()
                if (tex.isNotEmpty()) { flush(); out += Segment.Math(tex) }
                j = m.range.last + 1
            }
            text.append(chunk, j, chunk.length)
        }
        for (m in fence.findAll(markdown)) {
            val chunk = markdown.substring(i, m.range.first)
            if (inFence) text.append(chunk) else prosePart(chunk)
            text.append(m.value)
            inFence = !inFence
            i = m.range.last + 1
        }
        val rest = markdown.substring(i)
        if (inFence) text.append(rest) else prosePart(rest)
        flush()
        return out
    }

    private val DISPLAY = Regex("""\$\$([\s\S]+?)\$\$|\\\[([\s\S]+?)\\]""")
    private val INLINE_PAREN = Regex("""\\\(([\s\S]+?)\\\)""")
    // $…$ only when it looks like maths: no space just inside the dollars, and some TeX or a ^ or _.
    private val INLINE_DOLLAR = Regex("""(?<![\\$\w])\$(?!\s)([^$\n]+?)(?<!\s)\$(?![\w$])""")
    private val CODE_SPAN = Regex("`[^`\n]*`")

    private fun prose(text: String): String {
        // Code spans are cut out first and put back afterwards.
        val spans = ArrayList<String>()
        var s = CODE_SPAN.replace(text) { spans += it.value; "\u0000${spans.size - 1}\u0000" }
        s = DISPLAY.replace(s) { m ->
            val tex = m.groupValues[1].ifEmpty { m.groupValues[2] }
            // Its own paragraph; each line of an aligned block on its own line.
            "\n\n" + tex.split(Regex("""\\\\""")).map { toUnicode(it) }.filter { it.isNotBlank() }
                .joinToString("  \n") + "\n\n"
        }
        s = INLINE_PAREN.replace(s) { toUnicode(it.groupValues[1]) }
        s = INLINE_DOLLAR.replace(s) { m ->
            val tex = m.groupValues[1]
            if (tex.any { it == '\\' || it == '^' || it == '_' || it == '=' } || tex.length <= 3) toUnicode(tex) else m.value
        }
        return Regex("\u0000(\\d+)\u0000").replace(s) { spans[it.groupValues[1].toInt()] }
    }

    /** One formula's TeX → Unicode. Anything it doesn't know is left readable rather than dropped. */
    fun toUnicode(tex: String): String = Parser(tex.trim()).parse().replace(Regex(" {2,}"), " ").trim()

    private class Parser(val s: String) {
        var i = 0

        fun parse(stopAt: Char? = null): String {
            val out = StringBuilder()
            while (i < s.length) {
                val c = s[i]
                when {
                    stopAt != null && c == stopAt -> return out.toString()
                    c == '{' -> { i++; out.append(parse('}')); i++ }
                    c == '}' -> i++
                    c == '\\' -> out.append(command())
                    c == '^' -> { i++; out.append(script(SUPER, "^")) }
                    c == '_' -> { i++; out.append(script(SUB, "_")) }
                    c == '&' -> i++
                    c == '~' -> { out.append(' '); i++ }
                    else -> { out.append(c); i++ }
                }
            }
            return out.toString()
        }

        /** The next argument: {…} or one character / command. */
        fun arg(): String {
            while (i < s.length && s[i] == ' ') i++
            if (i >= s.length) return ""
            return when (s[i]) {
                '{' -> { i++; parse('}').also { i++ } }
                '\\' -> command()
                else -> s[i++].toString()
            }
        }

        fun optional(): String? {
            if (i < s.length && s[i] == '[') {
                val end = s.indexOf(']', i)
                if (end > i) return s.substring(i + 1, end).also { i = end + 1 }
            }
            return null
        }

        fun script(map: Map<Char, Char>, mark: String): String {
            val a = arg()
            return if (a.isNotEmpty() && a.all { it in map }) a.map { map.getValue(it) }.joinToString("")
            else if (a.length == 1) "$mark$a" else "$mark($a)"
        }

        fun command(): String {
            i++ // backslash
            if (i >= s.length) return ""
            val start = i
            if (!s[i].isLetter()) {
                val c = s[i++]
                return when (c) {
                    ',', ';', ':', '>', ' ' -> " "
                    '!' -> ""
                    '{', '}', '$', '%', '&', '#', '_' -> c.toString()
                    '|' -> "‖"
                    '\\' -> "\n"
                    else -> c.toString()
                }
            }
            while (i < s.length && s[i].isLetter()) i++
            val name = s.substring(start, i)
            return when (name) {
                "frac", "dfrac", "tfrac", "cfrac" -> {
                    val a = arg(); val b = arg()
                    "${group(a)}/${group(b)}"
                }
                "sqrt" -> {
                    val n = optional()
                    val a = arg()
                    (n?.let { idx -> idx.map { SUPER[it] ?: it }.joinToString("") } ?: "") + "√" + group(a)
                }
                "text", "textrm", "mathrm", "mathbf", "mathit", "mathsf", "mathtt", "operatorname", "textbf", "textit", "boldsymbol", "mbox", "mathcal", "mathbb" -> {
                    val a = arg()
                    if (name == "mathbb") a.map { BB[it] ?: it }.joinToString("") else a
                }
                "left", "right", "big", "Big", "bigg", "Bigg", "bigl", "bigr", "Bigl", "Bigr", "displaystyle", "textstyle", "limits", "nolimits" -> {
                    // \left( → (, \left. → nothing
                    if (i < s.length && s[i] == '.') { i++; "" } else ""
                }
                "xrightarrow", "overset", "stackrel", "underset" -> {
                    val a = arg()
                    if (name == "xrightarrow") " →($a) " else { val b = arg(); "$b($a)" }
                }
                "overline", "bar" -> arg() + "̅"
                "hat" -> arg() + "̂"
                "vec" -> arg() + "⃗"
                "dot" -> arg() + "̇"
                "begin", "end" -> { arg(); "" }
                else -> SYMBOLS[name] ?: if (name in NAMES) name else name
            }
        }

        /** Brackets around a fraction's part or a root's argument only when it needs them. */
        fun group(a: String): String {
            val t = a.trim()
            // One number, one name (dx, sin) or one power (x²); 2√x needs brackets: 1/(2√x).
            val simple = t.length <= 1 || t.all { it.isDigit() || it == '.' } || t.all { it.isLetter() } ||
                (t.first().isLetterOrDigit() && t.drop(1).all { it in "²³¹⁰⁴⁵⁶⁷⁸⁹ⁿ" }) ||
                (t.startsWith("√") && t.length == 2) ||
                (t.startsWith("(") && t.endsWith(")") && t.count { it == '(' } == 1)
            return if (simple) t else "($t)"
        }
    }

    private val NAMES = setOf("sin", "cos", "tan", "cot", "sec", "csc", "log", "ln", "exp", "lim", "max", "min", "sup", "inf", "det", "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh", "gcd", "deg", "dim", "ker", "mod")

    private val SYMBOLS = mapOf(
        "to" to " → ", "rightarrow" to " → ", "Rightarrow" to " ⇒ ", "leftarrow" to " ← ", "Leftarrow" to " ⇐ ",
        "leftrightarrow" to " ↔ ", "Leftrightarrow" to " ⇔ ", "iff" to " ⇔ ", "implies" to " ⇒ ", "mapsto" to " ↦ ",
        "leq" to " ≤ ", "le" to " ≤ ", "geq" to " ≥ ", "ge" to " ≥ ", "neq" to " ≠ ", "ne" to " ≠ ", "approx" to " ≈ ",
        "equiv" to " ≡ ", "sim" to " ~ ", "simeq" to " ≃ ", "propto" to " ∝ ", "ll" to " ≪ ", "gg" to " ≫ ",
        "cdot" to "·", "times" to "×", "div" to "÷", "pm" to "±", "mp" to "∓", "ast" to "∗", "circ" to "∘",
        "infty" to "∞", "partial" to "∂", "nabla" to "∇", "int" to "∫", "iint" to "∬", "oint" to "∮", "sum" to "Σ", "prod" to "∏",
        "in" to " ∈ ", "notin" to " ∉ ", "subset" to " ⊂ ", "subseteq" to " ⊆ ", "supset" to " ⊃ ", "cup" to " ∪ ", "cap" to " ∩ ",
        "emptyset" to "∅", "varnothing" to "∅", "forall" to "∀", "exists" to "∃", "neg" to "¬", "land" to " ∧ ", "lor" to " ∨ ",
        "cdots" to "⋯", "ldots" to "…", "dots" to "…", "vdots" to "⋮", "quad" to "  ", "qquad" to "    ",
        "angle" to "∠", "degree" to "°", "perp" to "⊥", "parallel" to "∥", "therefore" to "∴", "because" to "∵",
        "langle" to "⟨", "rangle" to "⟩", "lfloor" to "⌊", "rfloor" to "⌋", "lceil" to "⌈", "rceil" to "⌉",
        "lvert" to "|", "rvert" to "|", "vert" to "|", "mid" to " | ", "Vert" to "‖", "prime" to "′", "ell" to "ℓ", "hbar" to "ℏ",
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "varepsilon" to "ε", "zeta" to "ζ",
        "eta" to "η", "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν",
        "xi" to "ξ", "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "varphi" to "φ",
        "chi" to "χ", "psi" to "ψ", "omega" to "ω", "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ",
        "Pi" to "Π", "Sigma" to "Σ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    )

    private val SUPER = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '−' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾', 'n' to 'ⁿ', 'i' to 'ⁱ', 'x' to 'ˣ', 'k' to 'ᵏ',
        'a' to 'ᵃ', 'b' to 'ᵇ', 'm' to 'ᵐ', 't' to 'ᵗ', 'T' to 'ᵀ', '′' to '′',
    )
    private val SUB = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄', '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎', 'n' to 'ₙ', 'i' to 'ᵢ', 'k' to 'ₖ', 'm' to 'ₘ', 'x' to 'ₓ',
        'a' to 'ₐ', 'e' to 'ₑ', 'j' to 'ⱼ', 't' to 'ₜ',
    )
    private val BB = mapOf('R' to 'ℝ', 'N' to 'ℕ', 'Z' to 'ℤ', 'Q' to 'ℚ', 'C' to 'ℂ')
}
