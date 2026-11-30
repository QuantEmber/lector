package app.lector.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryViewTest {

    private fun e(title: String, format: String = "epub", added: Long = 0, opened: Long = 0) =
        LibraryEntry(uri = "content://$title", title = title, format = format, addedAt = added, lastOpened = opened)

    private val books = listOf(
        e("beta notes", "md", added = 30, opened = 0),
        e("Alpha Book", "epub", added = 10, opened = 200),
        e("Gamma", "pdf", added = 20, opened = 100),
        e("alpha appendix", "txt", added = 40, opened = 0),
    )

    private fun titles(sort: LibrarySort, query: String = "") =
        LibraryView.arrange(books, sort, query).map { it.title }

    @Test
    fun `title sort is case-insensitive A to Z`() {
        assertEquals(listOf("alpha appendix", "Alpha Book", "beta notes", "Gamma"), titles(LibrarySort.TITLE))
    }

    @Test
    fun `recently opened first, never-opened after them by title`() {
        assertEquals(listOf("Alpha Book", "Gamma", "alpha appendix", "beta notes"), titles(LibrarySort.RECENT))
    }

    @Test
    fun `recently added first`() {
        assertEquals(listOf("alpha appendix", "beta notes", "Gamma", "Alpha Book"), titles(LibrarySort.ADDED))
    }

    @Test
    fun `type groups by format, then title within a format`() {
        assertEquals(listOf("Alpha Book", "beta notes", "Gamma", "alpha appendix"), titles(LibrarySort.TYPE))
    }

    @Test
    fun `search matches any word fragment, ignoring case and accents`() {
        val list = books + e("Café Society", "epub", added = 50)
        assertEquals(listOf("alpha appendix", "Alpha Book"), LibraryView.arrange(list, LibrarySort.TITLE, "ALPH").map { it.title })
        assertEquals(listOf("Café Society"), LibraryView.arrange(list, LibrarySort.TITLE, "cafe").map { it.title })
    }

    @Test
    fun `search with several words needs all of them, in any order`() {
        assertEquals(listOf("Alpha Book"), titles(LibrarySort.TITLE, "book alpha"))
    }

    @Test
    fun `search also matches the file type`() {
        assertEquals(listOf("Gamma"), titles(LibrarySort.TITLE, "pdf"))
    }

    @Test
    fun `blank search keeps everything`() {
        assertEquals(4, titles(LibrarySort.TITLE, "   ").size)
    }

    @Test
    fun `sort survives a round trip through its saved name, unknown falls back to title`() {
        LibrarySort.entries.forEach { assertEquals(it, LibrarySort.fromSaved(it.name)) }
        assertEquals(LibrarySort.TITLE, LibrarySort.fromSaved("nonsense"))
        assertEquals(LibrarySort.TITLE, LibrarySort.fromSaved(null))
    }
}
