package net.bivrotha

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Signed envelopes (IN-P22): the signature vector, the webhook cases of the shared file, then the sender against a fake source. */
class EnvelopesTest {
    private class Fake(status: Int, answer: String) {
        val seen = mutableListOf<Pair<String, String?>>()
        val calls = AtomicInteger()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { x ->
                calls.incrementAndGet()
                seen.add(String(x.requestBody.readAllBytes()) to x.requestHeaders.getFirst(WEBHOOK_SIGNATURE_HEADER))
                val out = answer.toByteArray()
                x.sendResponseHeaders(status, out.size.toLong())
                x.responseBody.write(out)
                x.close()
            }
            start()
        }
        val url get() = "http://127.0.0.1:${server.address.port}/in"
        fun stop() = server.stop(0)
    }

    private fun env(id: String) = mapOf<String, Any?>(
        "id" to id, "type" to "acme.form.submitted", "occurred_at" to "2026-12-19T10:00:00Z", "person" to mapOf("id" to "acc_1"),
    )

    private fun section(name: String): Map<*, *> {
        val f = File("testdata/conformance.json").takeIf { it.exists() } ?: File("../conformance.json")
        return (parseJson(f.readText()) as Map<*, *>)[name] as Map<*, *>
    }

    @Test
    fun signatureVector() {
        assertEquals(
            "t=1797681600,v1=095900d381a461377547baa42d781cd1cb42e75a4e1980084cde3013403cc53e",
            signWebhook("whsec_test", "{\"a\":1}", 1797681600),
        )
    }

    @Test
    fun verifyChecksTheSecretToleranceAndRotatedSignatures() {
        val h = signWebhook("s", "{}", 1000)
        assertTrue(verifyWebhook("s", "{}", h, 0, 1300))
        assertFalse(verifyWebhook("s", "{}", h, 0, 1301))
        assertFalse(verifyWebhook("other", "{}", h, 0, 1000))
        assertFalse(verifyWebhook("s", "{ }", h, 0, 1000))
        assertFalse(verifyWebhook("s", "{}", null, 0, 1000))
        assertTrue(verifyWebhook("s", "{}", signWebhook("old", "{}", 1000) + ",v1=" + signWebhook("s", "{}", 1000).split(",v1=")[1], 0, 1000))
    }

    @Test
    fun webhookRotationVectors() {
        val cases = section("webhookRotation")["cases"] as List<*>
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            c as Map<*, *>
            assertEquals(c["expect"], verifyWebhook(c["secret"] as String, c["body"] as String, c["header"] as String, 0, (c["now"] as Number).toLong()), c["name"] as String)
        }
    }

    @Test
    fun sharedWebhookVectors() {
        var n = 0
        for (c in section("webhooks")["cases"] as List<*>) {
            c as Map<*, *>
            if (c["signature"] != "v1" || c["bare"] == true) continue
            val now = (c["now"] as Number).toLong()
            val skew = (c["skew"] as Number?)?.toLong() ?: 0
            val body = c["body"] as String
            val valid = (c["expect"] as Map<*, *>)["error"] != "webhook_signature_invalid"
            assertEquals(valid, verifyWebhook("whsec_test", if (c["tamper"] == true) "$body " else body, signWebhook(c["secret"] as String, body, now + skew), 0, now), c["name"] as String)
            n++
        }
        assertTrue(n > 0)
    }

    @Test
    fun constructEventRunsEverySharedWebhookCase() {
        val cases = section("webhooks")["cases"] as List<*>
        assertTrue(cases.size >= 17)
        for (c in cases) {
            c as Map<*, *>
            val name = c["name"] as String
            val secret = c["secret"] as String
            val body = c["body"] as String
            val now = (c["now"] as Number).toLong()
            val t = now + ((c["skew"] as Number?)?.toLong() ?: 0)
            val sig = when (c["signature"]) {
                "v1" -> signWebhook(secret, body, t)
                "v1_overlap" -> signWebhook("another", body, t) + ",v1=" + signWebhook(secret, body, t).split(",v1=")[1]
                "bad" -> signWebhook("another", body, t)
                "sha256" -> "sha256=" + javax.crypto.Mac.getInstance("HmacSHA256").also { it.init(javax.crypto.spec.SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
                    .doFinal(body.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
                else -> null
            }
            val bare = c["bare"] == true
            val headers = if (bare) emptyMap() else (c["headers"] as Map<*, *>).entries.associate { it.key as String to it.value as String }
            val seen = if (c["tamper"] == true) "$body " else body
            val expect = c["expect"] as Map<*, *>
            val build = { constructEvent(secret, seen, headers, sig, if (bare) c["event"] as String else null, null, c["strict"] == true, 0, now) }
            if (expect["error"] != null) {
                assertEquals(expect["error"], assertFailsWith<BivrothaException>(name) { build() }.code, name)
            } else {
                val ev = build()
                assertEquals(expect["type"], ev.type, name)
                assertEquals(expect["family"], ev.family, name)
                assertEquals(expect["deliveryId"], ev.deliveryId, name)
            }
        }
    }

    @Test
    fun signsTheRawBodyAndReturnsThePerItemResults() {
        val f = Fake(202, """{"accepted":1,"results":[{"id":"a","status":"accepted","events":1},{"id":"b","status":"ignored","events":0}]}""")
        try {
            val r = sendEnvelopes(f.url, "whsec", listOf(env("a"), env("b")), 1766138400)
            assertEquals(listOf("accepted", "ignored"), r.map { it.status })
            assertEquals(2, (parseJson(f.seen[0].first) as List<*>).size)
            assertTrue(verifyWebhook("whsec", f.seen[0].first, f.seen[0].second, 0, 1766138400))
        } finally { f.stop() }
    }

    @Test
    fun oneEnvelopeIsPostedAsAnObject() {
        val f = Fake(202, """{"accepted":1}""")
        try {
            sendEnvelopes(f.url, "s", listOf(env("a")))
            assertEquals("a", (parseJson(f.seen[0].first) as Map<*, *>)["id"])
        } finally { f.stop() }
    }

    @Test
    fun refusesAnEmptyOrOversizedBatchWithoutARequest() {
        val f = Fake(202, "{}")
        try {
            for (batch in listOf(emptyList(), List(MAX_ENVELOPE_BATCH + 1) { env("e$it") })) {
                assertEquals("too_many", assertFailsWith<BivrothaException> { sendEnvelopes(f.url, "s", batch) }.code)
            }
            assertEquals(0, f.calls.get())
        } finally { f.stop() }
    }

    @Test
    fun signedEnvelopeBatchConformance() {
        val cases = section("signedEnvelopeBatch")["cases"] as List<*>
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            c as Map<*, *>
            val name = c["name"] as String
            val f = Fake((c["status"] as Number?)?.toInt() ?: 202, deepJson(c["answer"] ?: emptyMap<String, Any?>()))
            try {
                val sent = List((c["envelopes"] as Number).toInt()) { env("e${it + 1}") }
                if (c["error"] != null) {
                    val e = assertFailsWith<BivrothaException>(name) { sendEnvelopes(f.url, "s", sent) }
                    assertEquals(c["error"], e.code, name)
                    c["message"]?.let { assertEquals(it as String?, e.detail, name) }
                } else {
                    val want = (c["returns"] as List<*>).map {
                        it as Map<*, *>
                        EnvelopeResult(it["id"] as String, it["status"] as String, (it["events"] as Number).toInt(),
                            it["error"] as String?, it["lane"] as String?, it["reason"] as String?)
                    }
                    assertEquals(want, sendEnvelopes(f.url, "s", sent), name)
                }
                if (c.containsKey("request") && c["request"] == null) assertEquals(0, f.calls.get(), name)
            } finally { f.stop() }
        }
    }
}
