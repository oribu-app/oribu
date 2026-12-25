package app.oribu.service

import org.junit.Assert.assertEquals
import org.junit.Test

class RequestPacerTest {
    @Test
    fun `only a successful answer is read as data`() {
        assertEquals(null, ApiHttp.errorReason(200))
        assertEquals(ApiErrorReason.UNAUTHORIZED, ApiHttp.errorReason(403))
        assertEquals(ApiErrorReason.NOT_FOUND, ApiHttp.errorReason(404))
        assertEquals(ApiErrorReason.RATE_LIMITED, ApiHttp.errorReason(429))
        assertEquals(ApiErrorReason.HTTP_ERROR, ApiHttp.errorReason(503))
    }

    @Test
    fun `spaces out requests to the same server only`() {
        var now = 0L
        val waits = mutableListOf<Long>()
        val pacer =
            RequestPacer(mapOf("a" to 100L, "b" to 100L), nowMs = { now }, sleep = {
                waits += it
                now += it
            })

        pacer.waitForSlot("a")
        pacer.waitForSlot("a")
        pacer.waitForSlot("b")
        pacer.waitForSlot("unlimited")
        now += 30
        pacer.waitForSlot("a")
        now += 500
        pacer.waitForSlot("a")

        assertEquals(listOf(100L, 70L), waits)
    }
}
