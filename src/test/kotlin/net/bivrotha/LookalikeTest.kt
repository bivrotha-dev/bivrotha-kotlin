package net.bivrotha

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The lookalike section of sdk/conformance.json (testdata/ in the mirror). */
class LookalikeTest {
    @Suppress("UNCHECKED_CAST")
    @Test fun conformance() {
        val file = File("testdata/conformance.json").takeIf { it.exists() } ?: File("../conformance.json")
        val cases = ((parseJson(file.readText()) as Map<*, *>)["lookalike"] as Map<*, *>)["cases"] as List<Map<String, Any?>>
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            val name = c["name"] as String
            val seen = ArrayList<Any?>()
            // Reader has no method: a body means POST
            val r = Reader { url, body ->
                seen.add(mapOf("method" to if (body != null) "POST" else "GET", "path" to java.net.URI(url).path,
                    "body" to body?.let { parseJson(it) }))
                200 to deepJson(c["response"])
            }
            val bv = Bivrotha("pk", Files.createTempDirectory("bvr").toFile(), "https://e", reader = r)
            val call = c["call"] as Map<String, Any?>
            val opts = call["options"] as? Map<String, Any?> ?: emptyMap()
            val run = {
                if (call["op"] == "lookalike") bv.lookalike(call["context"] as? Map<String, Any?>, opts)
                else bv.lookalikeScore(call["seed"] as String, opts)
            }
            if (c["error"] == true) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                assertTrue(seen.isEmpty(), name)
                continue
            }
            assertEquals(c["result"], run(), name)
            assertEquals(listOf(c["request"]), seen, name)
        }
    }
}
