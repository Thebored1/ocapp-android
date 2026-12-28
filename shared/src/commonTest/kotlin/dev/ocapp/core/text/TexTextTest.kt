package dev.ocapp.core.text

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TexTextTest {
    @Test fun fractionsRootsAndPowers() {
        assertEquals("1/(2√x)", TexText.toUnicode("""\frac{1}{2\sqrt{x}}"""))
        assertEquals("(√(x+h)-√x)/h", TexText.toUnicode("""\frac{\sqrt{x+h}-\sqrt{x}}{h}"""))
        assertEquals("x² + y¹⁰", TexText.toUnicode("""x^2 + y^{10}"""))
        assertEquals("x^(1/2)", TexText.toUnicode("""x^{1/2}"""))
        assertEquals("a ≤ b → ∞", TexText.toUnicode("""a \leq b \to \infty"""))
        assertEquals("³√8", TexText.toUnicode("""\sqrt[3]{8}"""))
    }

    @Test fun displayMathBecomesItsOwnParagraph() {
        val md = "Nothing hidden:\n\n$$\\frac{\\sqrt{x+h}-\\sqrt{x}}{h}$$\n\nMultiply"
        val out = TexText.readable(md)
        assertTrue("(√(x+h)-√x)/h" in out, out)
        assertFalse("$$" in out)
    }

    @Test fun moneyAndCodeAreLeftAlone() {
        assertEquals("It costs \$5 and \$10 today.", TexText.readable("It costs \$5 and \$10 today."))
        val code = "```\n\$\$x^2\$\$\n```"
        assertEquals(code, TexText.readable(code))
        assertEquals("Use `\$x^2\$` here", TexText.readable("Use `\$x^2\$` here"))
    }

    @Test fun inlineMath() {
        assertEquals("so x² = 4", TexText.readable("so \$x^2 = 4\$"))
        assertEquals("so π here", TexText.readable("so \\(\\pi\\) here"))
    }
}

class TexSegmentsTest {
    @Test fun splitsAtDisplayMath() {
        val s = TexText.segments("Before:\n\n$$\\frac{1}{2}$$\n\nAfter \$x\$.\n\n```\n\$\$nope\$\$\n```")
        assertEquals(3, s.size, s.toString())
        assertEquals(TexText.Segment.Math("\\frac{1}{2}"), s[1])
        assertTrue((s[2] as TexText.Segment.Text).markdown.contains("\$\$nope\$\$"))
    }

    @Test fun noMathIsOneSegment() {
        assertEquals(listOf(TexText.Segment.Text("plain")), TexText.segments("plain"))
    }
}
