package app.oribu.data.db

import org.junit.Assert.assertEquals
import org.junit.Test

class SchemaDowngradesTest {
    @Test
    fun `every version after the baseline has an undo script`() {
        val expected = (SchemaDowngrades.BASELINE + 1..AppDatabase.VERSION).toSet()

        assertEquals(expected, SchemaDowngrades.scripts.keys)
    }
}
