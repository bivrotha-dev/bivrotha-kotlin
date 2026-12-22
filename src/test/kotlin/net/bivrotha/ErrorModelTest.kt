package net.bivrotha

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** DX-81: the shared errorModel cases, then the batch retry loop that follows them. */
class ErrorModelTest {
    @Test
    fun sharedErrorModel() {
        val root = (parseJson(File("testdata/conformance.json").readText()) as Map<*, *>)["errorModel"] as Map<*, *>
        val cases = root["cases"] as List<*>
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            c as Map<*, *>
            val name = c["name"] as String
            val headers = (c["headers"] as? Map<*, *>).orEmpty()
            val body = c["body"].let { if (it is String) it else deepJson(it) }
            val e = BivrothaException.from(
                (c["status"] as Number).toInt(), body,
                headers.entries.firstOrNull { it.key.toString().lowercase() == "retry-after" }?.value as String?)
            val want = c["expect"] as Map<*, *>
            want["code"]?.let { assertEquals<Any?>(it, e.code, name) }
            want["retryable"]?.let { assertEquals(it, e.retryable, name) }
            if (want.containsKey("retryAfter")) assertEquals((want["retryAfter"] as Number?)?.toInt(), e.retryAfter, name)
        }
    }

    /** OP-45: quota_exceeded exposes its detail, is never retryable, keeps the queue and sends nothing until resetsAt; rate_limited stays retryable. */
    @Test
    fun quotaStopKeepsQueue() {
        val body = """{"error":"quota_exceeded","meter":"accepted_events","scope":"plan","limit":100000,"used":100000,"resetsAt":"2999-01-01T00:00:00Z","upgradeUrl":"https://app.bivrotha.com/billing?orgId=o1"}"""
        val e = BivrothaException.from(429, body)
        assertTrue(e is QuotaExceededException)
        e as QuotaExceededException
        assertEquals(false, e.retryable)
        assertEquals("accepted_events", e.meter)
        assertEquals("plan", e.scope)
        assertEquals(100000, e.limit)
        assertEquals(100000, e.used)
        assertEquals("2999-01-01T00:00:00Z", e.resetsAt)
        assertEquals("https://app.bivrotha.com/billing?orgId=o1", e.upgradeUrl)
        // an older server's body names no retryable
        assertEquals(false, BivrothaException.from(429, """{"error":"quota_exceeded"}""").retryable)
        assertEquals(true, BivrothaException.from(429, """{"error":"rate_limited"}""").retryable)

        var sends = 0
        val t = object : Transport {
            override fun post(url: String, body: String) = send(url, body).status
            override fun send(url: String, body: String, headers: Map<String, String>): TransportAnswer {
                sends++
                return TransportAnswer(429, body0)
            }
            val body0 = body
        }
        val c = Bivrotha("pk", Files.createTempDirectory("bvq").toFile(), transport = t)
        c.setConsent(Consent.GRANTED)
        c.track("a")
        c.flush()
        assertEquals(1, sends)
        c.flush() // paused until resetsAt: nothing goes out, the event is kept
        assertEquals(1, sends)
    }

    /** A 503 that says retryable:false is dropped; a retryable 409 stays and its retryAfter holds the next flush. */
    @Test
    fun flushFollowsRetryable() {
        var status = 503
        var answer = """{"error":"profile_unavailable","retryable":false}"""
        var sends = 0
        val t = object : Transport {
            override fun post(url: String, body: String) = send(url, body).status
            override fun send(url: String, body: String, headers: Map<String, String>): TransportAnswer {
                sends++
                return TransportAnswer(status, answer)
            }
        }
        val d = Files.createTempDirectory("bvr").toFile()
        val c = Bivrotha("pk", d, transport = t)
        c.setConsent(Consent.GRANTED)
        c.track("a")
        c.flush()
        val first = sends
        assertTrue(first > 0)
        c.flush() // retryable:false dropped the batch: nothing left to send
        assertEquals(first, sends)
        status = 409
        answer = """{"error":"busy","retryable":true,"retryAfter":60}"""
        c.track("b")
        c.flush()
        val second = sends
        c.flush()
        assertEquals(second, sends)
    }
}
