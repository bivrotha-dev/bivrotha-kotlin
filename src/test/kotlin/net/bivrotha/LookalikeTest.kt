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
            val want = c["request"] as? Map<String, Any?>
            val status = (c["status"] as? Number)?.toInt() ?: 200
            // Reader has no method: a body means POST
            val r = object : Reader {
                override fun send(url: String, body: String?) = send(url, body, emptyMap())
                override fun send(url: String, body: String?, headers: Map<String, String>): Pair<Int, String> {
                    val rec = linkedMapOf<String, Any?>("method" to if (body != null) "POST" else "GET",
                        "path" to java.net.URI(url).path, "body" to body?.let { parseJson(it) })
                    (want?.get("headers") as? Map<*, *>)?.let { h -> rec["headers"] = h.keys.associateWith { headers[it] } }
                    seen.add(rec)
                    return status to deepJson(c["response"])
                }
            }
            val bv = Bivrotha("pk", Files.createTempDirectory("bvr").toFile(), "https://e", reader = r)
            (c["visitorToken"] as? String)?.let { bv.setVisitorToken(it) }
            val call = c["call"] as Map<String, Any?>
            val opts = call["options"] as? Map<String, Any?> ?: emptyMap()
            val run = {
                if (call["op"] == "lookalike") bv.lookalike(call["context"] as? Map<String, Any?>, opts)
                else bv.lookalikeScore(call["seed"] as String, opts)
            }
            val typed = c["error"] as? Map<*, *>
            if (typed != null) {
                val e = assertFailsWith<BivrothaException>(name) { run() }
                assertEquals((typed["status"] as Number).toInt(), e.status, name)
                assertEquals(typed["code"], e.code, name)
                assertEquals<List<Any?>>(listOf(want), seen, name)
                continue
            }
            if (c["error"] == true) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                assertTrue(seen.isEmpty(), name)
                continue
            }
            assertEquals<Any?>(c["result"], run(), name)
            assertEquals<List<Any?>>(listOf(want), seen, name)
        }
    }

    /** The recommend section: candidates pass through, removed comes back typed. */
    @Suppress("UNCHECKED_CAST")
    @Test fun recommendConformance() {
        val file = File("testdata/conformance.json").takeIf { it.exists() } ?: File("../conformance.json")
        val cases = ((parseJson(file.readText()) as Map<*, *>)["recommend"] as Map<*, *>)["cases"] as List<Map<String, Any?>>
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            val name = c["name"] as String
            val call = (c["call"] as Map<*, *>)["body"] as Map<String, Any?>
            val want = c["request"] as Map<*, *>
            var sent: Map<*, *>? = null
            val r = Reader { url, body ->
                assertEquals(want["path"], java.net.URI(url).path, name)
                sent = parseJson(body!!) as Map<*, *>
                200 to deepJson(c["response"])
            }
            val bv = Bivrotha("pk", Files.createTempDirectory("bvr").toFile(), "https://e",
                transport = { _, _ -> 200 }, reader = r)
            bv.setConsent(Consent.GRANTED)
            val out = bv.recommendations(RecommendRequest(catalog = call["catalog"] as String?,
                candidates = call["candidates"] as List<Map<String, Any?>>?, limit = (call["limit"] as Number?)?.toInt()))
            // subject is the SDK's own (consent-gated); the rest of the body passes through
            val wantBody = want["body"] as Map<*, *>
            for (k in listOf("catalog", "candidates", "limit")) assertEquals(wantBody[k], sent!![k], "$name: $k")
            val result = c["result"] as Map<*, *>
            // most cases do not carry `removed`: an answer without it has none
            assertEquals((result["removed"] as List<Map<*, *>>?).orEmpty().map { RemovedItem(it["id"] as String, it["reason"] as String) },
                out.removed, name)
            assertEquals(result["recId"], out.recId, name)
            assertEquals(result["strategy"], out.strategy, name)
            assertEquals(result["variant"], out.variant, name)
            assertEquals(result["fallback"], out.fallback, name)
            assertEquals(result["personalized"], out.personalized, name)
        }
    }
}
