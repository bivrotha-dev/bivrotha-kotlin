package net.bivrotha

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Edge : Transport {
    val bodies = ArrayList<String>()
    val urls = ArrayList<String>()
    var status = 200
    var offline = false
    var onlyAccepted = false
    val appHeaders = ArrayList<String?>()
    override fun post(url: String, body: String): Int {
        if (offline) throw java.io.IOException("offline")
        if (status !in 200..299 && onlyAccepted) return status // conformance records accepted batches only
        urls.add(url); bodies.add(body); return status
    }
    override fun post(url: String, body: String, headers: Map<String, String>): Int {
        val n = urls.size
        return post(url, body).also { if (urls.size > n) appHeaders.add(headers["X-Bivrotha-App"]) }
    }
}

/** The events of a batch body with its `defaults` applied (subject, context, provenance merge one level deep). */
fun eventsOf(body: String): List<Map<*, *>> {
    val b = parseJson(body) as Map<*, *>
    val d = b["defaults"] as Map<*, *>? ?: emptyMap<String, Any?>()
    return (b["events"] as List<*>).map { it as Map<*, *> }.map { ev ->
        val out = LinkedHashMap<Any?, Any?>()
        for ((k, v) in d) out[k] = v
        for ((k, v) in ev) {
            val base = d[k]
            out[k] = if (v is Map<*, *> && base is Map<*, *> && k.toString() in setOf("context", "subject", "provenance")) {
                LinkedHashMap<Any?, Any?>().also { m -> m.putAll(base); m.putAll(v) }
            } else v
        }
        out
    }
}

class BivrothaTest {
    private fun tmp(): File = Files.createTempDirectory("bvr").toFile().also { it.deleteRecursively() }

    @Test fun nothingSentBeforeConsent() {
        val e = Edge(); val d = tmp()
        val c = Bivrotha("pk", d, "https://e/", transport = e)
        c.track("a"); c.flush()
        assertTrue(e.bodies.isEmpty()); assertFalse(d.exists())
        c.setConsent(Consent.GRANTED)
        assertEquals(listOf("https://e/v1/batch?k=pk"), e.urls)
        assertTrue(""""eventName":"a"""" in e.bodies[0] && "bivrotha-kotlin" in e.bodies[0])
    }

    @Test fun deniedDrops() {
        val e = Edge(); val c = Bivrotha("pk", tmp(), transport = e)
        c.setConsent(Consent.DENIED); c.track("a"); c.setConsent(Consent.GRANTED)
        assertTrue(e.bodies.isEmpty())
    }

    @Test fun diskQueueSurvivesRestart() {
        val e = Edge(); val d = tmp()
        e.offline = true
        val c1 = Bivrotha("pk", d, transport = e)
        c1.setConsent(Consent.GRANTED); c1.track("a"); c1.track("b")
        e.offline = false
        Bivrotha("pk", d, transport = e).setConsent(Consent.GRANTED)
        assertTrue(""""eventName":"a"""" in e.bodies[0] && """"eventName":"b"""" in e.bodies[0])
    }

    @Test fun revokePurgesAndNotifies() {
        val e = Edge(); val d = tmp()
        e.status = 503
        val c = Bivrotha("pk", d, transport = e)
        c.setConsent(Consent.GRANTED); c.track("a")
        assertTrue(File(d, "bvr_q.jsonl").exists())
        e.status = 200
        c.setConsent(Consent.DENIED)
        assertFalse(File(d, "bvr_q.jsonl").exists())
        assertTrue("consent.revoke" in e.bodies.last())
    }

    // Android passes context.filesDir (app-private, may not exist yet on first run, survives process death).
    @Test fun androidFilesDirLifecycle() {
        val e = Edge(); val d = File(tmp(), "files/bivrotha")
        e.offline = true
        val c1 = Bivrotha("pk", d, transport = e)
        c1.setConsent(Consent.GRANTED); c1.track("a")
        assertTrue(File(d, "bvr_q.jsonl").exists() && File(d, "bvr_aid").exists())
        val id = File(d, "bvr_aid").readText()
        e.offline = false
        val c2 = Bivrotha("pk", d, transport = e) // process restart: new instance, same dir
        c2.setConsent(Consent.GRANTED)
        assertTrue(id in e.bodies[0])
        assertEquals(id, File(d, "bvr_aid").readText())
    }

    // Shared with sdk/react-native and sdk/swift; the JDK has no JSON parser, so a tiny one reads the cases.
    @Test fun sharedConformance() {
        val root = (parseJson(File("testdata/conformance.json").readText()) as Map<*, *>)["mobile"] as Map<*, *>
        val cases = root["cases"] as List<*>
        val inv = root["invariants"] as Map<*, *>
        assertTrue(cases.isNotEmpty())
        for (v in (root["bucket"] as List<*>).map { it as Map<*, *> }) {
            assertEquals(v["value"], "%.12f".format(java.util.Locale.ROOT, Flags.bucket(v["salt"] as String, v["flag"] as String, v["subject"] as String)))
        }
        for (c in cases.map { it as Map<*, *> }) {
            // a case that `requires` an ability (e.g. "timer": a fake clock) is skipped: this runner has none
            if (c["requires"] != null) continue
            // a case that names `sdks` without kotlin is another SDK's behaviour (react-native's withdrawal route)
            if ((c["sdks"] as List<*>?)?.contains("kotlin") == false) continue
            val name = c["name"] as String
            val e = Edge().apply { onlyAccepted = true }; val d = tmp()
            val mk = { Bivrotha("pk", d, "https://e", transport = e) }
            var client = mk()
            for (st in (c["steps"] as List<*>).map { it as Map<*, *> }) when (st["do"]) {
                "track" -> repeat(((st["times"] as Double?) ?: 1.0).toInt()) { client.track(st["name"] as String) }
                "flush" -> client.flush()
                "consent" -> client.setConsent(Consent.valueOf((st["state"] as String).uppercase()))
                "net" -> { e.offline = st["state"] == "offline"; e.status = if (st["state"] == "503") 503 else 200 }
                "restart" -> client = mk()
                else -> throw AssertionError("$name: unknown step")
            }
            val want = c["expect"] as Map<*, *>
            val sent = e.bodies.map { b -> Regex(""""eventName":"([^"]*)"""").findAll(b).map { it.groupValues[1] }.toList() }
            want["sent"]?.let { assertEquals(it, sent, name) }
            (want["sentCounts"] as List<*>?)?.let { w -> assertEquals(w.map { (it as Double).toInt() }, sent.map { it.size }, name) }
            val idRe = Regex(inv["eventId"] as String)
            for (b in e.bodies) {
                for (ev in eventsOf(b)) {
                    assertTrue(idRe.matches(ev["eventId"] as String), name)
                    assertTrue(inv["purpose"] in (ev["purposes"] as List<*>), name)
                    assertEquals(inv["schemaVersion"], ev["schemaVersion"], name)
                }
            }
            (want["wire"] as Map<*, *>?)?.let { w ->
                val body = parseJson(e.bodies.first()) as Map<*, *>
                for (k in w["defaults"] as List<*>) assertTrue(k in (body["defaults"] as Map<*, *>), "$name: defaults.$k")
                for (k in (w["eventsOmit"] as List<*>?).orEmpty())
                    for (ev in body["events"] as List<*>) assertFalse(k in (ev as Map<*, *>), "$name: event.$k")
            }
            (want["path"] as String?)?.let { assertEquals("https://e$it", e.urls.first(), name) }
            if (want["storageEmpty"] == true) assertFalse(d.exists(), name)
            if (want["queueEmpty"] == true) assertTrue(File(d, "bvr_q.jsonl").let { !it.exists() || it.readText().isBlank() }, name)
        }
    }

    // The app id header (EV-70): sdk/conformance.json "appId" section; a case naming `sdks` without kotlin is skipped.
    @Test fun appIdConformance() {
        val root = (parseJson(File("testdata/conformance.json").readText()) as Map<*, *>)["appId"] as Map<*, *>
        for (c in (root["cases"] as List<*>).map { it as Map<*, *> }) {
            if ((c["sdks"] as List<*>?)?.contains("kotlin") == false) continue
            val name = c["name"] as String
            val e = Edge()
            val client = Bivrotha("pk", tmp(), "https://e", transport = e, appId = c["appId"] as String?)
            for (st in (c["steps"] as List<*>).map { it as Map<*, *> }) when (st["do"]) {
                "track" -> client.track(st["name"] as String)
                "flush" -> client.flush()
                "consent" -> client.setConsent(Consent.valueOf((st["state"] as String).uppercase()))
                else -> throw AssertionError("$name: unknown step")
            }
            assertTrue(e.appHeaders.isNotEmpty(), name)
            val want = (c["expect"] as Map<*, *>)["header"]
            for (h in e.appHeaders) assertEquals(want, h, name)
        }
    }
}
