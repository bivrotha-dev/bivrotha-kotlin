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
    override fun post(url: String, body: String): Int {
        if (offline) throw java.io.IOException("offline")
        urls.add(url); bodies.add(body); return status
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
        val root = parseJson(File("../react-native/mobile-conformance.json").readText()) as Map<*, *>
        val cases = root["cases"] as List<*>
        assertTrue(cases.isNotEmpty())
        for (c in cases.map { it as Map<*, *> }) {
            val name = c["name"] as String
            val e = Edge(); val d = tmp()
            val mk = { Bivrotha("pk", d, "https://e", transport = e) }
            var client = mk()
            for (st in (c["steps"] as List<*>).map { it as Map<*, *> }) when (st["do"]) {
                "track" -> client.track(st["name"] as String)
                "flush" -> client.flush()
                "consent" -> client.setConsent(Consent.valueOf((st["state"] as String).uppercase()))
                "net" -> { e.offline = st["state"] == "offline"; e.status = if (st["state"] == "503") 503 else 200 }
                "restart" -> client = mk()
                else -> throw AssertionError("$name: unknown step")
            }
            val want = c["expect"] as Map<*, *>
            val sent = e.bodies.map { b -> Regex(""""eventName":"([^"]*)"""").findAll(b).map { it.groupValues[1] }.toList() }
            assertEquals(want["sent"], sent, name)
            (want["path"] as String?)?.let { assertEquals("https://e$it", e.urls.first(), name) }
            if (want["storageEmpty"] == true) assertFalse(d.exists(), name)
            if (want["queueEmpty"] == true) assertTrue(File(d, "bvr_q.jsonl").let { !it.exists() || it.readText().isBlank() }, name)
        }
    }
}

private fun parseJson(src: String): Any? {
    var i = 0
    fun ws() { while (src[i].isWhitespace()) i++ }
    fun str(): String {
        val sb = StringBuilder(); i++
        while (src[i] != '"') {
            if (src[i] == '\\') { i++; when (val ch = src[i]) { 'n' -> sb.append('\n'); 'u' -> { sb.append(src.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }; else -> sb.append(ch) } } else sb.append(src[i])
            i++
        }
        i++; return sb.toString()
    }
    fun value(): Any? {
        ws()
        return when (src[i]) {
            '{' -> { i++; val m = LinkedHashMap<String, Any?>(); ws()
                if (src[i] == '}') i++ else while (true) { ws(); val k = str(); ws(); i++; m[k] = value(); ws(); if (src[i++] == '}') break }
                m }
            '[' -> { i++; val l = ArrayList<Any?>(); ws()
                if (src[i] == ']') i++ else while (true) { l.add(value()); ws(); if (src[i++] == ']') break }
                l }
            '"' -> str()
            else -> { val j = i; while (src[i] !in ",}] \n\r\t") i++; when (val t = src.substring(j, i)) { "true" -> true; "false" -> false; "null" -> null; else -> t.toDouble() } }
        }
    }
    return value()
}
