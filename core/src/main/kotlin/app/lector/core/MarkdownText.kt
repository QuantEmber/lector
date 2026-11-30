package app.lector.core

/**
 * Markdown → speakable text (GitHub issue #9). TTS engines read syntax literally
 * ("asterisk asterisk wonderful app"), so the markup is removed and only the words a
 * reader would see on a rendered page are kept. Deliberately conservative: emphasis
 * markers must hug a word (`**word**`), so `2 * 3`, `snake_case_names` and other
 * plain text stay exactly as written. Not a full CommonMark parser, and it does not
 * need to be: the output is listened to, not rendered.
 */
object MarkdownText {

    fun toSpeakable(markdown: String): String {
        val out = StringBuilder()
        var inFence = false
        for (raw in markdown.replace("\r\n", "\n").replace('\r', '\n').lineSequence()) {
            if (FENCE.matches(raw)) { inFence = !inFence; continue } // drop the ``` line itself
            if (inFence) { out.append(raw).append('\n'); continue } // code text is kept verbatim
            val line = blockLine(raw) ?: continue
            out.append(inline(line)).append('\n')
        }
        return out.toString()
            .lineSequence().joinToString("\n") { it.trim() }
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    /** Strips line-level markers; returns null for lines that carry no readable text. */
    private fun blockLine(line: String): String? {
        if (REF_DEFINITION.matches(line) || RULE.matches(line) || SETEXT.matches(line) || TABLE_RULE.matches(line)) {
            return null
        }
        var s = line
        s = FOOTNOTE_DEFINITION.replace(s, "")
        s = HEADING.replace(s, "").replace(HEADING_CLOSE, "")
        s = QUOTE.replace(s, "")
        s = BULLET.replace(s, "")
        s = TASK_BOX.replace(s, "")
        if (s.trimStart().startsWith("|")) s = s.trim().trim('|').replace(Regex("""\s*\|\s*"""), ", ")
        return s
    }

    private fun inline(line: String): String {
        // Protect backslash escapes so "\*" survives as a literal "*".
        var s = ESCAPE.replace(line) { (ESCAPE_BASE + it.groupValues[1][0].code).toChar().toString() }
        s = IMAGE.replace(s, "$1")
        s = LINK.replace(s, "$1")
        s = REF_LINK.replace(s, "$1")
        s = FOOTNOTE_REF.replace(s, "")
        if (s.length <= LONG_LINE) s = CODE.replace(s, "$1")
        if (s.length > LONG_LINE) {
            // A single enormous line (minified or hostile input): pair-matching would cost
            // far more than it is worth, so just drop the paired markers in one pass.
            s = s.replace("**", "").replace("__", "").replace("~~", "").replace("`", "")
        } else repeat(2) { // twice, for nesting like ***both*** or **bold _and italic_**
            s = BOLD_STAR.replace(s, "$1")
            s = BOLD_UNDER.replace(s, "$1")
            s = STRIKE.replace(s, "$1")
            s = ITALIC_STAR.replace(s, "$1")
            s = ITALIC_UNDER.replace(s, "$1")
        }
        return s.map { if (it.code in ESCAPE_BASE..ESCAPE_BASE + 0x7F) (it.code - ESCAPE_BASE).toChar() else it }
            .joinToString("")
    }

    // Spans are length-bounded ({1,300} etc.): a long line of unmatched markers must cost
    // linear time, not quadratic. Real emphasis and link text are far shorter.

    /** Lines longer than this skip pair-matching (see [inline]); real paragraphs are far shorter. */
    private const val LONG_LINE = 20_000

    // Private Use Area block used as a placeholder for escaped ASCII punctuation.
    private const val ESCAPE_BASE = 0xE000

    private val FENCE = Regex("""^\s{0,3}(```|~~~).*$""")
    private val REF_DEFINITION = Regex("""^\s{0,3}\[(?!\^)[^\]]+]:\s*\S+.*$""")
    private val FOOTNOTE_DEFINITION = Regex("""^\s{0,3}\[\^[^\]]+]:\s*""")
    private val RULE = Regex("""^\s{0,3}([-*_])(\s*\1){2,}\s*$""")
    private val SETEXT = Regex("""^\s{0,3}=+\s*$""")
    private val TABLE_RULE = Regex("""^\s*\|?\s*:?-{3,}:?\s*(\|\s*:?-{3,}:?\s*)*\|?\s*$""")
    private val HEADING = Regex("""^\s{0,3}#{1,6}\s+""")
    private val HEADING_CLOSE = Regex("""\s+#+\s*$""")
    private val QUOTE = Regex("""^\s{0,3}(>\s?)+""")
    private val BULLET = Regex("""^\s*[-*+]\s+""")
    private val TASK_BOX = Regex("""^\[[ xX]]\s+""")

    private val ESCAPE = Regex("""\\([\\`*_{}\[\]()#+\-.!|~>])""")
    private val IMAGE = Regex("""!\[([^\]]{0,500})]\([^)]{0,2000}\)""")
    private val LINK = Regex("""\[([^\]^][^\]]{0,500})]\([^)]{0,2000}\)""")
    private val REF_LINK = Regex("""\[([^\]^][^\]]{0,500})]\[[^\]]{0,200}]""")
    private val FOOTNOTE_REF = Regex("""\[\^[^\]]+]""")
    private val CODE = Regex("""`{1,3}([^`]{1,500}?)`{1,3}""")
    private val BOLD_STAR = Regex("""\*\*(?=\S)(.{1,300}?)(?<=\S)\*\*""")
    private val BOLD_UNDER = Regex("""(?<!\w)__(?=\S)(.{1,300}?)(?<=\S)__(?!\w)""")
    private val STRIKE = Regex("""~~(?=\S)(.{1,300}?)(?<=\S)~~""")
    private val ITALIC_STAR = Regex("""(?<![\w*])\*(?=[^\s*])(.{1,300}?)(?<=[^\s*])\*(?![\w*])""")
    private val ITALIC_UNDER = Regex("""(?<!\w)_(?=[^\s_])(.{1,300}?)(?<=[^\s_])_(?!\w)""")
}
