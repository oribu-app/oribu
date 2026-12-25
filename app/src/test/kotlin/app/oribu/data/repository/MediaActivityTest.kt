package app.oribu.data.repository

import app.oribu.data.db.entity.ActivityEntity
import app.oribu.data.db.entity.MediaItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaActivityTest {
    private val stored = MediaItemEntity(id = 1, type = "livro", title = "", status = "lendo", addedDateMs = 0, currentProgress = 10)

    @Test
    fun `the log keeps what changed and ignores background changes`() {
        val read = stored.copy(currentProgress = 25, lastActivityMs = 99)
        val logged = ActivityEntity.between(stored, read)
        assertEquals(10, logged?.progressBefore)
        assertEquals(25, logged?.progress)
        assertEquals(99L, logged?.happenedAtMs)
        assertNull(ActivityEntity.between(stored, stored.copy(status = "lido")))
    }

    @Test
    fun `only status and progress count as activity`() {
        assertTrue(MediaRepository.isActivity(stored, stored.copy(currentProgress = 11)))
        assertTrue(MediaRepository.isActivity(stored, stored.copy(status = "lido")))
        assertFalse(MediaRepository.isActivity(stored, stored.copy(rating = 5.0, personalNotes = "x", favorite = true)))
    }
}
