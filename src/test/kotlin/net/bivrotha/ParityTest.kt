package net.bivrotha

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ParityTest {
    private fun tmp() = Files.createTempDirectory("bvr").toFile().also { it.deleteRecursively() }
    private val nameRe = Regex(""""eventName":"([^"]+)"""")
    private fun names(e: Edge) =
        nameRe.findAll(e.bodies.joinToString()).map { it.groupValues[1] }.toList()

    @Test fun groupAliasAndLifecycle() {
        val e = Edge()
        val c = Bivrotha("pk", tmp(), batchSize = 1, transport = e)
        c.setConsent(Consent.GRANTED)
        c.group("g1", mapOf("plan" to "pro"))
        c.alias("old")
        val life = AppLifecycle(c)
        life.onForeground(); life.onForeground(); life.onBackground(); life.onForeground()
        val want = listOf("group", "alias", "app_opened", "app_backgrounded", "app_opened")
        assertEquals(want, names(e))
        assertTrue(""""${'$'}group_id":"g1"""" in e.bodies[1])
        assertTrue(""""cold":true""" in e.bodies[2] && """"cold":false""" in e.bodies[4])
    }

    @Test fun killSwitchDropsEverything() {
        val e = Edge()
        val reader = Reader { url, _ ->
            assertTrue(url.endsWith("/v1/sdk-config?k=pk")); 200 to """{"enabled":false}"""
        }
        val c = Bivrotha("pk", tmp(), transport = e, reader = reader)
        c.track("held")
        assertEquals(false, c.refreshConfig()["enabled"])
        c.setConsent(Consent.GRANTED); c.track("a"); c.flush()
        assertTrue(e.bodies.isEmpty())
    }
}
