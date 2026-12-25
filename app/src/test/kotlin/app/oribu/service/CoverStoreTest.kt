package app.oribu.service

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.TimeUnit

class CoverStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `only old files that no item uses are deleted`() {
        val now = TimeUnit.DAYS.toMillis(20_000)
        val url = "https://images.example.com/a.jpg"

        fun file(
            name: String,
            ageDays: Long,
        ) = folder.newFile(name).apply { setLastModified(now - TimeUnit.DAYS.toMillis(ageDays)) }
        val used = file(CoverStore.fileName(url), ageDays = 30)
        val recent = file("recent", ageDays = 0)
        val old = file("old", ageDays = 2)
        assertEquals(listOf(old), CoverStore.unused(listOf(used, recent, old), setOf(url), now))
    }
}
