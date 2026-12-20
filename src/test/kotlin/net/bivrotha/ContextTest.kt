package net.bivrotha

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** EV-18 event ids, EV-20 batch defaults, DX-107 trace, EV-21 typed context and EV-22 session id. */
class ContextTest {
    private fun tmp(): File = Files.createTempDirectory("bvr").toFile().also { it.deleteRecursively() }

    private fun section(name: String): Map<*, *> =
        (parseJson(File("testdata/conformance.json").readText()) as Map<*, *>)[name] as Map<*, *>

    private fun ran(c: Map<*, *>) = (c["sdks"] as List<*>?)?.contains("kotlin") != false

    @Test fun eventIdFromConformance() {
        for (c in (section("eventIdFrom")["cases"] as List<*>).map { it as Map<*, *> }) {
            val parts = (c["parts"] as List<*>).map { it as String }.toTypedArray()
            assertEquals(c["expected"], eventIdFrom(c["namespace"] as String, *parts), c["name"] as String)
        }
    }

    @Test fun eventIdFromRejectsEmptyNamespace() {
        assertTrue(runCatching { eventIdFrom("", "a") }.isFailure)
    }

    @Test fun traceConformance() {
        for (c in (section("trace")["cases"] as List<*>).map { it as Map<*, *> }) {
            if (!ran(c)) continue
            val name = c["name"] as String
            val e = Edge()
            val tp = c["traceparent"] as String?
            val perEvent = Bivrotha("pk", tmp(), "https://e", transport = e)
            perEvent.setConsent(Consent.GRANTED)
            perEvent.track("a", traceparent = tp); perEvent.flush()
            val viaOption = Edge()
            val b = Bivrotha("pk", tmp(), "https://e", transport = viaOption, traceparent = { tp })
            b.setConsent(Consent.GRANTED); b.track("a"); b.flush()
            val want = (c["expect"] as Map<*, *>)["traceparent"]
            for (edge in listOf(e, viaOption)) {
                assertEquals(1, edge.bodies.size, name) // the event itself is still sent
                assertEquals(want, eventsOf(edge.bodies[0])[0]["traceparent"], name)
            }
        }
    }

    @Test fun traceparentRules() {
        val ok = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        assertEquals(ok, validTraceparent(ok))
        assertNull(validTraceparent(null))
        assertNull(validTraceparent("ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"))
        // a throwing option sends none, and the per-event value wins over the option
        val e = Edge()
        val c = Bivrotha("pk", tmp(), "https://e", transport = e, traceparent = { throw IllegalStateException("no tracer") })
        c.setConsent(Consent.GRANTED); c.track("a"); c.flush()
        assertFalse("traceparent" in eventsOf(e.bodies[0])[0])
        val own = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-00"
        val e2 = Edge()
        val c2 = Bivrotha("pk", tmp(), "https://e", transport = e2, traceparent = { ok })
        c2.setConsent(Consent.GRANTED); c2.track("a", traceparent = own); c2.flush()
        assertEquals(own, eventsOf(e2.bodies[0])[0]["traceparent"])
    }

    @Test fun typedContextConformance() {
        for (c in (section("typedContext")["cases"] as List<*>).map { it as Map<*, *> }) {
            if (!ran(c)) continue
            val name = c["name"] as String
            val e = Edge()
            val own = (c["init"] as Map<*, *>?)?.get("sessionId") as String?
            val client = Bivrotha("pk", tmp(), "https://e", transport = e, sessionId = own?.let { id -> { id } })
            for (st in (c["steps"] as List<*>).map { it as Map<*, *> }) when (st["do"]) {
                "track" -> client.track(st["name"] as String)
                "flush" -> client.flush()
                "consent" -> client.setConsent(Consent.valueOf((st["state"] as String).uppercase()))
                else -> throw AssertionError("$name: unknown step")
            }
            val want = c["expect"] as Map<*, *>
            val ctxs = e.bodies.flatMap { eventsOf(it) }.map { it["context"] as Map<*, *> }
            assertTrue(ctxs.isNotEmpty(), name)
            val ids = ctxs.map { it["sessionId"] }.toSet()
            when (val w = want["sessionId"]) {
                "same" -> assertEquals(1, ids.size, name)
                null -> {}
                else -> assertEquals(setOf(w), ids, name)
            }
            for ((k, v) in (want["context"] as Map<*, *>?).orEmpty()) for (x in ctxs) assertEquals(v, x[k], name)
        }
    }

    @Test fun batchDefaultsHoistSharedFields() {
        val a = mapOf("eventName" to "a", "purposes" to listOf("P"), "subject" to mapOf("id" to "x"),
            "context" to mapOf("locale" to "en", "sessionId" to "s1"))
        val b = mapOf("eventName" to "b", "purposes" to listOf("P"), "subject" to mapOf("id" to "x"),
            "context" to mapOf("locale" to "en", "sessionId" to "s2"))
        val w = toWireBatch(listOf(a, b), "2026-01-01T00:00:00Z")
        assertEquals("2026-01-01T00:00:00Z", w.defaults["sentAt"])
        assertEquals(listOf("P"), w.defaults["purposes"])
        assertEquals(mapOf("id" to "x"), w.defaults["subject"])
        assertEquals(mapOf("locale" to "en"), w.defaults["context"])
        assertEquals(mapOf("eventName" to "a", "context" to mapOf("sessionId" to "s1")), w.events[0])
        // one event hoists nothing; only sentAt is in defaults
        val one = toWireBatch(listOf(a), "t")
        assertEquals(a, one.events[0]); assertEquals(mapOf<String, Any?>("sentAt" to "t"), one.defaults)
        // whole numbers keep their integer form on the wire
        assertTrue(""""schemaVersion":1,""" in wireJson(mapOf("schemaVersion" to 1.0, "x" to 1.5)))
    }

    @Test fun sentAtIsStampedAtSendNotQueue() {
        var now = 1_000_000L
        val e = Edge(); e.offline = true; val d = tmp()
        val c = Bivrotha("pk", d, "https://e", transport = e, clock = { now })
        c.setConsent(Consent.GRANTED); c.track("a")
        val queued = File(d, "bvr_q.jsonl")
        assertFalse("sentAt" in queued.readText()) // the disk queue keeps the plain event form
        now += 3_600_000; e.offline = false; c.flush()
        val body = parseJson(e.bodies[0]) as Map<*, *>
        assertEquals(java.time.Instant.ofEpochMilli(now).toString(), (body["defaults"] as Map<*, *>)["sentAt"])
    }

    @Test fun sessionRollsAfterTimeoutAndConfigWins() {
        var now = 1_000_000L
        val e = Edge(); val d = tmp()
        val reader = Reader { _, _ -> 200 to """{"sessionTimeoutSeconds":60}""" }
        val c = Bivrotha("pk", d, "https://e", transport = e, reader = reader, clock = { now }, sessionTimeoutMs = 10 * 60_000L)
        c.setConsent(Consent.GRANTED)
        fun sid(): String { c.track("a"); c.flush(); return (eventsOf(e.bodies.last())[0]["context"] as Map<*, *>)["sessionId"] as String }
        val first = sid()
        now += 5 * 60_000
        assertEquals(first, sid()) // inside the option's 10 minutes
        c.refreshConfig()
        now += 61_000
        assertNotEquals(first, sid()) // the property's 60 s wins
    }

    @Test fun contextCarriesTheHostFactsAndOnlyValidKeys() {
        val e = Edge()
        val host = HostInfo(surface = "android", osName = "Android", osVersion = "15", deviceModel = "Pixel 9", deviceType = "mobile",
            appName = "buyer", appVersion = "3.2.0", appBuild = "412", appNamespace = "com.example.buyer", installSource = "store",
            screenWidth = 1080, screenHeight = 2400, screenDensity = 2.75)
        val c = Bivrotha("pk", tmp(), "https://e", transport = e, host = host, network = { "wifi" })
        c.setConsent(Consent.GRANTED)
        c.openUrl("app://x/y?utm_source=mail&utm_campaign=spring&other=1")
        c.screen("Home"); c.flush()
        val ctx = eventsOf(e.bodies[0]).last()["context"] as Map<*, *>
        assertEquals("android", ctx["surface"])
        assertEquals(mapOf("name" to "buyer", "version" to "3.2.0", "build" to "412", "namespace" to "com.example.buyer", "installSource" to "store"), ctx["app"])
        assertEquals(mapOf("name" to "Android", "version" to "15"), ctx["os"])
        assertEquals(mapOf("model" to "Pixel 9", "type" to "mobile"), ctx["device"])
        assertEquals(mapOf("width" to 1080.0, "height" to 2400.0, "density" to 2.75, "name" to "Home"), ctx["screen"])
        assertEquals(mapOf("type" to "wifi"), ctx["network"])
        assertEquals(mapOf("source" to "mail", "name" to "spring"), ctx["campaign"])
        val allowed = setOf("locale", "timezone", "surface", "app", "os", "device", "screen", "network", "campaign", "sessionId")
        assertTrue(allowed.containsAll(ctx.keys.map { it.toString() }))
    }

    @Test fun detectOnAPlainJvmUsesSafeDefaults() {
        val h = HostInfo.detect()
        assertEquals("other", h.surface)
        assertEquals(System.getProperty("os.name"), h.osName)
        assertNull(h.deviceModel)
    }
}
