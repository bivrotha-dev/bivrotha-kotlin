package net.bivrotha

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The vectors of sdk/conformance.d/dx-sdk-helpers.json `identifierHelpers`. */
class IdentifiersTest {
    @Suppress("UNCHECKED_CAST")
    @Test fun conformance() {
        val file = File("testdata/conformance.json").takeIf { it.exists() } ?: File("../conformance.json")
        val cases = ((parseJson(file.readText()) as Map<*, *>)["identifierHelpers"] as Map<*, *>)["cases"] as List<Map<String, Any?>>
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            val input = c["input"]
            val code = c["defaultCallingCode"] as String?
            val got = when (c["fn"]) {
                "normalizeEmail" -> Identifiers.normalizeEmail(input as String)
                "normalizePhone" -> Identifiers.normalizePhone(input as String, code)
                "hashIdentifier" -> Identifiers.hashIdentifier(c["kind"] as String, input as String, code)
                else -> Identifiers.scrubPii(input, (c["allow"] as List<String>?) ?: emptyList(), (c["deny"] as List<String>?) ?: emptyList())
            }
            assertEquals(c["expect"], got, c["name"] as String)
        }
    }
}
