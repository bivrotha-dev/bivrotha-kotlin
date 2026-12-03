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
}
