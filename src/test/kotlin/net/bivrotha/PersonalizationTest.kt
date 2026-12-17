package net.bivrotha

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReadEdge : Reader {
    val routes = HashMap<String, String>()
    val calls = ArrayList<Pair<String, String?>>()
    var status = 200
    override fun send(url: String, body: String?): Pair<Int, String> {
        calls.add(url to body)
        val path = url.substringBefore('?')
        return status to (routes.entries.firstOrNull { path.endsWith(it.key) }?.value ?: "{}")
    }
}

class PersonalizationTest {
    private fun tmp(): File = Files.createTempDirectory("bvr").toFile().also { it.deleteRecursively() }
    private val flagJson = """{"flags":[{"key":"checkout","enabled":true,"default_variant":"control","variants":[{"key":"treatment","weight":1}]}]}"""
    private fun make(r: ReadEdge, e: Edge, d: File = tmp()) = Bivrotha("pk", d, "https://e", batchSize = 1, transport = e, reader = r)

    @Test fun failsClosedWithoutPersonalization() {
        val r = ReadEdge().apply { routes["/v1/flags"] = flagJson }
        val c = make(r, Edge())
        assertEquals("control", c.variant("checkout"))
        c.setConsent(Consent.GRANTED)
        assertEquals("off", c.variant("checkout", fallback = "off"))
        assertTrue(c.features(listOf("*")).isEmpty())
        assertTrue(c.recommend(listOf("a")).isEmpty())
        assertTrue(r.calls.isEmpty())
    }

    @Test fun flagsEvaluateLocallyWithOneExposure() {
        val r = ReadEdge().apply { routes["/v1/flags"] = flagJson }
        val e = Edge()
        val c = make(r, e)
        c.setConsent(Consent.GRANTED); c.setPersonalization(true)
        assertEquals("treatment", c.variant("checkout"))
        assertEquals("treatment", c.variant("checkout"))
        assertEquals("x", c.variant("missing", fallback = "x"))
        assertEquals(1, r.calls.size)
        assertEquals(1, e.bodies.count { "\"\$exposure\"" in it })
    }

    @Test fun flagReadFailureReturnsFallback() {
        val r = ReadEdge().apply { status = 500 }
        val c = make(r, Edge())
        c.setConsent(Consent.GRANTED); c.setPersonalization(true)
        assertEquals("safe", c.variant("checkout", fallback = "safe"))
    }

    @Test fun featuresAndRecommend() {
        val r = ReadEdge().apply {
            routes["/features"] = """{"features":[{"key":"interest.shoes","value":0.7},{"key":"interest.bags"},{"key":"ltv","value":3}]}"""
            routes["/v1/recommend"] = """{"items":[{"itemId":"b","score":2},{"itemId":"a"}]}"""
        }
        val c = make(r, Edge())
        c.setConsent(Consent.GRANTED); c.setPersonalization(true); c.identify("acct 1")
        assertEquals(mapOf("interest.shoes" to 0.7, "interest.bags" to 0.0), c.features(listOf("interest.*")))
        assertEquals("https://e/v1/profiles/acct%201/features?k=pk&purpose=personalization", r.calls.last().first)
        assertEquals(listOf(RecItem("b", 2.0), RecItem("a", 0.0)), c.recommend(listOf("a", "b"), limit = 2))
        val body = parseJson(r.calls.last().second!!) as Map<*, *>
        assertEquals("acct 1", body["subject"])
        assertEquals(listOf("a", "b"), body["candidateIds"])
        assertFalse(body.containsKey("subjectId"))
    }

    @Test fun recommendSendsTheOneBodyAndIsNonPersonalWithoutPersonalization() {
        val r = ReadEdge().apply {
            routes["/v1/recommend"] = """{"recId":"r1","strategy":"trending","items":[{"id":"x",""" +
                """"score":3,"reason":{"code":"trending","text":"Trending now"},"title":"Shoe"}]}"""
        }
        val c = make(r, Edge())
        assertTrue(c.recommend(RecommendRequest(slot = "home")).items.isEmpty())
        assertTrue(r.calls.isEmpty()) // no consent: nothing sent
        c.setConsent(Consent.GRANTED)
        val out = c.recommend(RecommendRequest(catalog = "shop", strategy = "similar", itemId = "sku-1",
            filters = mapOf("inStock" to true, "price" to mapOf("max" to 100)), limit = 4))
        assertEquals("r1", out.recId)
        assertEquals("trending", out.items.single().reason?.code)
        assertEquals("Shoe", out.items.single().fields["title"])
        val body = parseJson(r.calls.last().second!!) as Map<*, *>
        assertFalse(body.containsKey("subject")) // personalization off: non-personal answer
        assertEquals("similar", body["strategy"])
        assertEquals(mapOf("inStock" to true, "price" to mapOf("max" to 100.0)), body["filters"])
        assertEquals(4.0, body["limit"])
    }

    @Test fun personalizationSurvivesRestartAndRevokePurges() {
        val r = ReadEdge(); val e = Edge(); val d = tmp()
        make(r, e, d).apply { setConsent(Consent.GRANTED); setPersonalization(true) }
        val c2 = make(r, e, d)
        c2.setConsent(Consent.GRANTED)
        assertTrue(c2.personalization)
        c2.setConsent(Consent.DENIED)
        assertFalse(c2.personalization)
        assertFalse(File(d, "bvr_pz").exists())
    }

    @Test fun evaluateAudienceRolloutAndGlob() {
        val f = Flag("checkout", true, "control", listOf(Variant("t", 1.0)))
        assertEquals("control", Flags.evaluate(f.copy(audience = "vip"), "u1").first)
        assertEquals("t", Flags.evaluate(f.copy(audience = "vip"), "u1", listOf("vip")).first)
        assertFalse(Flags.evaluate(f.copy(rolloutPct = 0.0), "u1").second)
        assertTrue(Flags.globMatch("a.b*", "a.bc"))
        assertFalse(Flags.globMatch("a.b*", "axbc"))
    }

    @Test fun screensDeepLinksPushAndWireShape() {
        val e = Edge()
        val c = make(ReadEdge(), e)
        c.setConsent(Consent.GRANTED)
        c.screen("Home"); c.screen("Cart")
        c.openUrl("myapp://product/1?utm_source=mail&token=secret#x")
        c.setPushToken("tok")
        val evs = e.bodies.flatMap { ((parseJson(it) as Map<*, *>)["events"] as List<*>).map { x -> x as Map<*, *> } }
        assertEquals(mapOf("screen" to "Cart", "from" to "Home"), evs[1]["attributes"])
        assertEquals(mapOf("link" to "myapp://product/1", "utm_source" to "mail"), evs[2]["attributes"])
        assertEquals(mapOf("provider" to "fcm", "token" to "tok"), evs[3]["attributes"])
        for (ev in evs) {
            assertEquals(listOf("PURPOSE_ANALYTICS"), ev["purposes"])
            assertEquals(setOf("locale", "timezone"), (ev["context"] as Map<*, *>).keys)
        }
    }

    @Test fun attributionSkipsMalformedEscapes() {
        assertEquals(emptyMap(), attribution("not a url"))
        assertEquals(mapOf("link" to "app://x", "utm_source" to "a b"), attribution("app://x?utm_medium=%E0%A4%A&utm_source=a+b"))
    }

    @Test fun uuidv7Layout() {
        val id = uuidv7(0x0123456789abL)
        assertTrue(Regex("^01234567-89ab-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$").matches(id), id)
    }
}
