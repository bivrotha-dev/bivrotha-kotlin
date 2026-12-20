package net.bivrotha

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * EV-48: install and update detection, the life-cycle events and the push receipts, driven by the
 * `appLifecycle` and `pushReceipts` sections of sdk/conformance.json (from sdk/conformance.d/ev-p17.json).
 */
class AppLifecycleTest {
    private fun tmp(): File = Files.createTempDirectory("bvr").toFile().also { it.deleteRecursively() }

    private fun cases(name: String): List<Map<*, *>> =
        ((parseJson(File("testdata/conformance.json").readText()) as Map<*, *>)[name] as Map<*, *>)["cases"]
            .let { it as List<*> }.map { it as Map<*, *> }

    private val kept = setOf("cold", "from", "previous_version", "previous_build", "link", "utm_source", "utm_medium",
        "message_id", "campaign_id", "journey_id", "channel", "action")

    /** [eventName, attributes] of every event the edge got, attributes narrowed to the ones the cases name. */
    private fun shape(e: Edge): List<List<Any?>> = e.bodies.flatMap { b ->
        ((parseJson(b) as Map<*, *>)["events"] as List<*>).map { ev ->
            ev as Map<*, *>
            val a = (ev["attributes"] as Map<*, *>).filterKeys { it in kept }
            listOf(ev["eventName"], a)
        }
    }

    private fun want(c: Map<*, *>) = ((c["expect"] as Map<*, *>)["events"] as List<*>).map { it as List<*> }

    @Test fun appLifecycleConformance() {
        for (c in cases("appLifecycle")) {
            val name = c["name"] as String
            val app = c["app"] as Map<*, *>
            val dir = tmp()
            val stored = c["stored"] as Map<*, *>?
            if (stored != null) { dir.mkdirs(); File(dir, "bvr_ver").writeText("${stored["version"]}\n${stored["build"]}") }
            val e = Edge()
            val bvr = Bivrotha("pk", dir, batchSize = 100, transport = e,
                host = HostInfo(appVersion = app["version"] as String, appBuild = app["build"] as String),
                autoLifecycle = c["autoLifecycle"] as Boolean? ?: true)
            if (c["consent"] == "granted") bvr.setConsent(Consent.GRANTED)
            val life = AppLifecycle(bvr)
            if (bvr.autoLifecycle) for (s in (c["steps"] as List<*>).map { it as Map<*, *> }) when (s["do"]) {
                "start" -> { bvr.trackInstallOrUpdate(); life.onForeground() }
                "foreground" -> { life.onBackground(); life.onForeground() }
                "background" -> life.onBackground()
                else -> bvr.openUrl(s["url"] as String)
            }
            bvr.flush()
            assertEquals(want(c), shape(e), name)
            val got = File(dir, "bvr_ver").takeIf { it.exists() }?.readText()
            val exp = ((c["expect"] as Map<*, *>)["stored"] ?: stored) as Map<*, *>?
            assertEquals(exp?.let { "${it["version"]}\n${it["build"]}" }, got, name)
        }
    }

    @Test fun versionSeenBeforeConsentIsWrittenWhenGranted() {
        val dir = tmp()
        val e = Edge()
        val bvr = Bivrotha("pk", dir, batchSize = 100, transport = e, host = HostInfo(appVersion = "2.4.1", appBuild = "311"))
        assertEquals("installed", bvr.trackInstallOrUpdate())
        assertFalse(dir.exists()) // nothing on disk before consent
        bvr.setConsent(Consent.GRANTED)
        assertTrue(File(dir, "bvr_ver").exists())
        bvr.flush()
        assertEquals(listOf("app_installed"), shape(e).map { it[0] })
    }

    @Test fun appWithoutAVersionSaysNothingAboutInstalls() {
        val e = Edge()
        val bvr = Bivrotha("pk", tmp(), transport = e, host = HostInfo())
        bvr.setConsent(Consent.GRANTED)
        assertNull(bvr.trackInstallOrUpdate())
        bvr.flush()
        assertTrue(e.bodies.isEmpty())
    }

    @Test fun aClientSendsOneColdOpenWhateverNumberOfAppLifecycles() {
        val e = Edge()
        val bvr = Bivrotha("pk", tmp(), batchSize = 100, transport = e)
        bvr.setConsent(Consent.GRANTED)
        val first = AppLifecycle(bvr)
        first.onForeground()
        val second = AppLifecycle(bvr)
        second.onBackground() // it never saw the foreground
        second.onForeground()
        bvr.flush()
        assertEquals(listOf(true, false), shape(e).map { (it[1] as Map<*, *>)["cold"] })
    }

    @Test fun pushReceiptsConformance() {
        for (c in cases("pushReceipts")) {
            val e = Edge()
            val bvr = Bivrotha("pk", tmp(), batchSize = 100, transport = e)
            if (c["consent"] == "granted") bvr.setConsent(Consent.GRANTED)
            for (s in (c["steps"] as List<*>).map { it as Map<*, *> }) {
                if (s["do"] == "pushReceived") bvr.pushReceived(s["payload"])
                else bvr.pushOpened(s["payload"], s["action"] as String?)
            }
            bvr.flush()
            assertEquals(want(c), shape(e), c["name"] as String)
        }
    }
}
