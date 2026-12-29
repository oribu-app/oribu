package app.oribu.model

import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySortTest {
    private fun item(
        title: String,
        rating: Double? = null,
    ) = MediaItem(type = MediaType.BOOK, title = title, status = MediaStatus.READ, rating = rating)

    private val items = listOf(item("zorro", 3.0), item("Água", 5.0), item("Banana"), item("azul", 5.0))

    private fun titles(
        sort: LibrarySort,
        descending: Boolean = false,
    ) = sort.sort(items, descending).map { it.title }

    @Test
    fun `titles ignore case and accents`() {
        assertEquals(listOf("Água", "azul", "Banana", "zorro"), titles(LibrarySort.TITLE))
    }

    @Test
    fun `items without a rating go last either way`() {
        assertEquals(listOf("zorro", "Água", "azul", "Banana"), titles(LibrarySort.RATING))
        assertEquals(listOf("Água", "azul", "zorro", "Banana"), titles(LibrarySort.RATING, descending = true))
    }

    @Test
    fun `a saved choice is read back and an unknown one is ignored`() {
        val choice = SortChoice(LibrarySort.RATING, descending = true)

        assertEquals(choice, SortChoice.fromPref(choice.prefValue))
        assertEquals(null, SortChoice.fromPref("SIZE:asc"))
        assertEquals(null, SortChoice.fromPref(null))
    }
}
