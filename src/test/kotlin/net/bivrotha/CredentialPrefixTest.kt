package net.bivrotha

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

// The vectors of sdk/conformance.json `credentialPrefix`, client = browser.
class CredentialPrefixTest {
    private fun make(key: String) = Bivrotha(key, Files.createTempDirectory("bvr").toFile(), "https://e", transport = Edge(), reader = ReadEdge())

    @Test fun refusesSecretAndManagementKeys() {
        for (key in listOf("bvk_topsecret", "bvpat_x")) {
            val e = assertFailsWith<BivrothaException> { make(key) }
            assertEquals("secret_key_in_client", e.code)
            assertEquals(0, e.status)
            assertFalse(e.message!!.contains("topsecret"))
        }
    }

    @Test fun acceptsPublicAndForeignPrefixes() {
        make("bvp_x")
        make("pk_live_x") // one warning, still initialises
    }
}
