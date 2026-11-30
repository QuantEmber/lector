package app.lector.data

import java.text.Normalizer

/** How the Library screen orders its books. The user's choice is saved by [name]. */
enum class LibrarySort(val label: String) {
    TITLE("Title"),
    RECENT("Last opened"),
    ADDED("Added"),
    TYPE("Type");

    companion object {
        /** Unknown or missing saved values fall back to [TITLE] (the order Lector always used). */
        fun fromSaved(name: String?): LibrarySort = entries.firstOrNull { it.name == name } ?: TITLE
    }
}

/**
 * Sorting and searching for the Library screen. Pure Kotlin (no Android), so it is
 * unit-tested directly. Search is forgiving on purpose: every word typed must appear
 * somewhere in the title or file type, in any order, ignoring case and accents
 * ("cafe" finds "Café Society", "book alpha" finds "Alpha Book").
 */
object LibraryView {

    fun arrange(entries: List<LibraryEntry>, sort: LibrarySort, query: String): List<LibraryEntry> {
        val words = fold(query).split(' ').filter { it.isNotBlank() }
        val matched = if (words.isEmpty()) entries else entries.filter { entry ->
            val haystack = fold(entry.title) + " " + fold(entry.format)
            words.all { it in haystack }
        }
        val byTitle = compareBy<LibraryEntry> { fold(it.title) }
        return when (sort) {
            LibrarySort.TITLE -> matched.sortedWith(byTitle)
            // Opened books newest first; never-opened ones follow, alphabetically.
            LibrarySort.RECENT -> matched.sortedWith(
                compareByDescending<LibraryEntry> { it.lastOpened > 0 }
                    .thenByDescending { it.lastOpened }
                    .then(byTitle),
            )
            LibrarySort.ADDED -> matched.sortedWith(compareByDescending<LibraryEntry> { it.addedAt }.then(byTitle))
            LibrarySort.TYPE -> matched.sortedWith(compareBy<LibraryEntry> { fold(it.format) }.then(byTitle))
        }
    }

    /** Lower-case, accents removed, runs of whitespace collapsed. */
    private fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "")
            .lowercase()
            .replace(Regex("""\s+"""), " ")
            .trim()
}
