package app.oribu.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiServicesTest {
    private val bundled = Secrets(igdbClientId = "id", igdbClientSecret = "secret")

    private fun refused(code: Int) = ApiException("IGDB", ApiErrorReason.HTTP_ERROR, code)

    @Test
    fun `only a refusal of the bundled key counts`() {
        assertTrue(ApiServices.isBuiltInKeyRejected(refused(403), bundled, bundled))
        assertFalse(ApiServices.isBuiltInKeyRejected(refused(500), bundled, bundled))
        assertFalse(ApiServices.isBuiltInKeyRejected(java.io.IOException(), bundled, bundled))
        assertFalse(ApiServices.isBuiltInKeyRejected(refused(403), bundled.copy(igdbClientSecret = "own"), bundled))
    }
}
