package app.oribu.ui.screens

import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Date

class LastTouchedTest {
    private fun item(
        id: Int,
        status: MediaStatus,
        added: Long,
        activity: Long? = null,
    ) = MediaItem(
        id = id,
        type = MediaType.BOOK,
        title = "",
        status = status,
        addedDate = Date(added),
        lastActivityDate = activity?.let { Date(it) },
    )

    @Test
    fun `an old item in progress wins over newer ones`() {
        val items =
            listOf(
                item(1, MediaStatus.READING, added = 1, activity = 50),
                item(2, MediaStatus.READING, added = 40),
                item(3, MediaStatus.READ, added = 60),
            )
        assertEquals(1, lastTouched(items)?.id)
    }

    @Test
    fun `without any in progress the last one touched is shown`() {
        val items = listOf(item(1, MediaStatus.READ, added = 1, activity = 50), item(2, MediaStatus.READ, added = 40))
        assertEquals(1, lastTouched(items)?.id)
        assertNull(lastTouched(emptyList()))
    }
}
