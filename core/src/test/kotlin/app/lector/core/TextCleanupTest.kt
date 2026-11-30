package app.lector.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speakable-text cleanup: GitHub issues #7 (entities), #4 (footnote markers), #9 (Markdown). */
class TextCleanupTest {

    private fun md(s: String) = TextExtractor.extract("notes.md", s.toByteArray())

    // ── #7: numeric XML/HTML entities must be decoded, never spoken ─────────────

    @Test
    fun `issue 7 - decimal nbsp entity becomes a space`() {
        val text = TextExtractor.htmlToText("<p>Chapter&#160;One</p>")
        assertEquals("Chapter One", text)
    }

    @Test
    fun `hex and decimal entities decode to their characters`() {
        val text = TextExtractor.htmlToText("<p>caf&#xE9; &#8212; d&#233;j&#xe0; vu &#x2019;</p>")
        assertEquals("café — déjà vu ’", text)
    }

    @Test
    fun `no entity text survives in a typical epub paragraph`() {
        val text = TextExtractor.htmlToText("<p>A&#160;B&nbsp;C&thinsp;D&#x00A0;E</p>")
        assertFalse(text, text.contains("&"))
        assertFalse(text, text.contains("#"))
        assertEquals("A B C D E", text)
    }

    @Test
    fun `escaped ampersand is decoded exactly once`() {
        // "&amp;#160;" in the source means the literal characters "&#160;" — not a space.
        assertEquals("AT&T and &#160;", TextExtractor.htmlToText("<p>AT&amp;T and &amp;#160;</p>"))
    }

    @Test
    fun `invalid numeric entity does not crash`() {
        val text = TextExtractor.htmlToText("<p>x&#99999999999;y</p>")
        assertTrue(text.startsWith("x") && text.endsWith("y"))
    }

    // ── #4: footnote markers must not glue onto the sentence ────────────────────

    @Test
    fun `issue 4 - epub3 noteref link is dropped`() {
        val html = """<p>The dog jumped over the bed.<a epub:type="noteref" href="#fn1">1</a> Then it ran out the door.</p>"""
        assertEquals("The dog jumped over the bed. Then it ran out the door.", TextExtractor.htmlToText(html))
    }

    @Test
    fun `superscript footnote link is dropped`() {
        val html = """<p>Over the bed.<sup><a href="notes.xhtml#n1" id="r1">[1]</a></sup> Then out.</p>"""
        assertEquals("Over the bed. Then out.", TextExtractor.htmlToText(html))
    }

    @Test
    fun `link wrapping a superscript marker is dropped`() {
        val html = """<p>Over the bed.<a href="#fn2"><sup>2</sup></a> Then out.</p>"""
        assertEquals("Over the bed. Then out.", TextExtractor.htmlToText(html))
    }

    @Test
    fun `doc-noteref role is dropped`() {
        val html = """<p>Bed.<a role="doc-noteref" href="#n3">3</a> Door.</p>"""
        assertEquals("Bed. Door.", TextExtractor.htmlToText(html))
    }

    @Test
    fun `plain superscript without a link is kept - it may be an exponent`() {
        assertEquals("x2 + y2", TextExtractor.htmlToText("<p>x<sup>2</sup> + y<sup>2</sup></p>"))
    }

    @Test
    fun `ordinary fragment links keep their text`() {
        val html = """<p>See <a href="#ch2">chapter two</a> for more.</p>"""
        assertEquals("See chapter two for more.", TextExtractor.htmlToText(html))
    }

    // ── #9: Markdown syntax must not be read aloud ──────────────────────────────

    @Test
    fun `issue 9 - bold asterisks are removed`() {
        assertEquals("What a wonderfull app here.", md("What a **wonderfull app** here."))
    }

    @Test
    fun `italic, underscore emphasis, strikethrough and inline code are unwrapped`() {
        assertEquals("one two three four five", md("*one* _two_ __three__ ~~four~~ `five`"))
    }

    @Test
    fun `snake_case identifiers and arithmetic are not mangled`() {
        assertEquals("call my_var_name now, 2 * 3 = 6", md("call my_var_name now, 2 * 3 = 6"))
    }

    @Test
    fun `headings, quotes, bullets and rules lose their markers`() {
        val text = md("# Title\n\n> quoted line\n\n- first\n* second\n+ third\n\n---\n\nEnd.")
        assertFalse(text, text.contains("#"))
        assertFalse(text, text.contains(">"))
        assertFalse(text, Regex("""(?m)^[-*+]""").containsMatchIn(text))
        assertFalse(text, text.contains("---"))
        listOf("Title", "quoted line", "first", "second", "third", "End.").forEach {
            assertTrue("missing '$it' in: $text", text.contains(it))
        }
    }

    @Test
    fun `links and images keep only their visible text`() {
        assertEquals(
            "Read the guide and look at the diagram now.",
            md("Read [the guide](https://example.org/g) and look at ![the diagram](img.png) now."),
        )
    }

    @Test
    fun `markdown footnote references and reference definitions are removed`() {
        val text = md("The dog jumped over the bed.[^1] Then it ran out.\n\n[home]: https://example.org\n\n[^1]: A footnote.")
        assertTrue(text, text.startsWith("The dog jumped over the bed. Then it ran out."))
        assertFalse(text, text.contains("[^"))
        assertFalse(text, text.contains("https://"))
        assertTrue(text, text.contains("A footnote."))
    }

    @Test
    fun `code fences are dropped but the code text stays`() {
        val text = md("Intro.\n\n```kotlin\nval x = 1\n```\n\nOutro.")
        assertFalse(text, text.contains("```"))
        assertTrue(text, text.contains("val x = 1"))
    }

    @Test
    fun `backslash escapes keep the literal character`() {
        assertEquals("5 * 3 and *not bold*", md("5 \\* 3 and \\*not bold\\*"))
    }

    @Test
    fun `plain txt files are untouched`() {
        val s = "Keep **this** exactly."
        assertEquals(s, TextExtractor.extract("notes.txt", s.toByteArray()))
    }

    // ── Hostile input must stay fast (regex backtracking guard) ─────────────────

    @Test(timeout = 3000)
    fun `unclosed noteref links in a large chapter finish quickly`() {
        val html = "<p>" + "word <a epub:type=\"noteref\" href=\"#n\">".repeat(20_000) + "</p>"
        TextExtractor.htmlToText(html)
    }

    @Test(timeout = 3000)
    fun `long markdown line full of unmatched emphasis finishes quickly`() {
        md("**a ".repeat(50_000) + "\n" + "*b _c ~~d ".repeat(30_000))
    }

    @Test
    fun `a very long ordinary line still loses its bold markers`() {
        val out = md("**bold** word ".repeat(3_000)) // ~42,000 chars on one line
        assertFalse(out.contains("*"))
        assertTrue(out.startsWith("bold word bold word"))
    }

    @Test(timeout = 3000)
    fun `huge anchor tag finishes quickly`() {
        TextExtractor.htmlToText("<a " + "x".repeat(200_000) + " href=\"#n\">1</a>")
    }
}
