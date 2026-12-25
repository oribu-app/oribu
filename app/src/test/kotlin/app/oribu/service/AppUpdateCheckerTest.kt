package app.oribu.service

import org.junit.Assert.assertEquals
import org.junit.Test

class AppUpdateCheckerTest {
    @Test
    fun `versions sort from oldest to newest, betas before their stable`() {
        val sorted = listOf("v1.0.0-b2", "1.0.0-b10", "v1.0.0", "1.0.1-b1", "v1.2.0", "1.10.0")
        assertEquals(sorted, sorted.shuffled().sortedWith(AppUpdateChecker::compareVersions))
        assertEquals(0, AppUpdateChecker.compareVersions("v1.0.0", "1.0.0"))
    }
}
