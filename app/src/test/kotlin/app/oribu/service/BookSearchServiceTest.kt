package app.oribu.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class BookSearchServiceTest {
    private val failing: () -> List<Int> = { throw IOException("offline") }

    @Test
    fun `a source that failed is only reported when no other found anything`() {
        assertEquals(listOf(1), BookSearchService.firstWithResults(failing, { listOf(1) }, { listOf(2) }))
        assertEquals(emptyList<Int>(), BookSearchService.firstWithResults({ emptyList<Int>() }))
        assertThrows(IOException::class.java) { BookSearchService.firstWithResults(failing, { emptyList() }) }
    }
}
