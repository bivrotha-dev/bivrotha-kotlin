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
    private fun make(r: ReadEdge, e: Edge, d: File = tmp()) = Bivrotha("pk", d, "https://e", batchSize = 1, transport = e, reader = r)

    @Test fun failsClosedWithoutPersonalization() {
        val r = ReadEdge()
        val c = make(r, Edge())
        c.setConsent(Consent.GRANTED)
        assertTrue(c.features(listOf("*")).isEmpty())
        assertTrue(c.recommend(listOf("a")).isEmpty())
        assertTrue(r.calls.isEmpty())
    }

    @Test fun featuresAndRecommend() {
        val r = ReadEdge().apply {
            routes["/features"] = """{"features":[{"key":"affinity:commerce.footwear","value":0.7},{"key":"affinity:commerce.bags"},{"key":"ltv","value":3}]}"""
            routes["/v1/recommend"] = """{"items":[{"itemId":"b","score":2},{"itemId":"a"}]}"""
        }
        val c = make(r, Edge())
        c.setConsent(Consent.GRANTED); c.setPersonalization(true); c.identify("acct 1")
        assertEquals(mapOf("affinity:commerce.footwear" to 0.7, "affinity:commerce.bags" to 0.0), c.features(listOf("affinity:*"))) // DX-5: `interest.*` is the old prefix and matches nothing
        assertEquals("https://e/v1/profiles/acct%201/features?k=pk&purpose=personalization&keys=affinity%3A*", r.calls.last().first)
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

    @Test fun recommendationsCarriesTheWholeResponse() {
        val r = ReadEdge().apply {
            routes["/v1/recommend"] = """{"recId":"r1","strategy":"trending","variant":"b","fallback":"no_consent",""" +
                """"personalized":false,"items":[{"id":"x","score":3}],"removed":[{"id":"z","reason":"seen"}]}"""
        }
        val c = make(r, Edge())
        val none = c.recommendations(RecommendRequest(slot = "home"))
        assertTrue(none.items.isEmpty() && r.calls.isEmpty()) // no consent: nothing sent
        assertEquals("no_consent", none.fallback)
        assertEquals(false, none.personalized)
        c.setConsent(Consent.GRANTED)
        val out = c.recommendations(RecommendRequest(slot = "home"))
        assertEquals("r1", out.recId)
        assertEquals("trending", out.strategy)
        assertEquals("b", out.variant)
        assertEquals("no_consent", out.fallback)
        assertEquals(false, out.personalized)
        assertEquals(listOf("x"), out.items.map { it.id })
        assertEquals(listOf(RemovedItem("z", "seen")), out.removed)
        assertEquals("r1", c.recommend(RecommendRequest(slot = "home")).recId) // the earlier name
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

    @Test fun globs() {
        assertTrue(globMatch("a.b*", "a.bc"))
        assertFalse(globMatch("a.b*", "axbc"))
    }

    @Test fun screensDeepLinksPushAndWireShape() {
        val e = Edge()
        val c = make(ReadEdge(), e)
        c.setConsent(Consent.GRANTED)
        c.screen("Home"); c.screen("Cart")
        c.openUrl("myapp://product/1?utm_source=mail&token=secret#x")
        c.setPushToken("tok")
        val evs = e.bodies.flatMap { eventsOf(it) }
        assertEquals(mapOf("screen" to "Cart", "from" to "Home"), evs[1]["attributes"])
        assertEquals(mapOf("link" to "myapp://product/1", "utm_source" to "mail"), evs[2]["attributes"])
        assertEquals(mapOf("provider" to "fcm", "token" to "tok"), evs[3]["attributes"])
        for (ev in evs) {
            assertEquals(listOf("PURPOSE_ANALYTICS"), ev["purposes"])
            val keys = (ev["context"] as Map<*, *>).keys
            assertTrue(keys.containsAll(listOf("locale", "timezone", "surface", "sessionId")), keys.toString())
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

    @Test fun accountCapProfileAndPreferences() {
        val r = ReadEdge().apply {
            routes["/v1/sdk-config"] = """{"maxAccountsPerDevice":2}"""
            routes["/a3"] = """{"known":true}"""
        }
        val e = Edge()
        val calls = ArrayList<Triple<String, String, String?>>()
        val req = Requester { m, u, b -> calls.add(Triple(m, u, b)); 200 to """{"values":{"tone":"short"}}""" }
        val c = Bivrotha("pk", tmp(), "https://e", batchSize = 1, transport = e, reader = r, requester = req)
        c.setConsent(Consent.GRANTED)
        c.refreshConfig()
        c.identify("a1"); c.identify("a2"); c.reset()
        val anon = c.subjectId
        c.identify("a3") // third account on a cap of 2: fresh anonymous id
        assertFalse(e.bodies.last().contains(anon))
        assertEquals(null, c.profile())
        c.setPersonalization(true)
        assertEquals(true, c.profile(explain = true)?.get("known"))
        assertTrue(r.calls.last().first.contains("explain=1"))
        assertTrue(c.setPreferences(mapOf("tone" to "short"))!!.containsKey("values"))
        assertEquals("PUT", calls.last().first)
        assertTrue(calls.last().second.endsWith("/v1/profiles/a3/preferences?k=pk"))
    }

    @Test fun setSizesSendsEntriesWithoutUnsetKeys() {
        val calls = ArrayList<Triple<String, String, String?>>()
        val req = Requester { m, u, b -> calls.add(Triple(m, u, b)); 200 to """{"values":{}}""" }
        val c = Bivrotha("pk", tmp(), "https://e", batchSize = 1, transport = Edge(), reader = ReadEdge(), requester = req)
        c.setConsent(Consent.GRANTED)
        c.setSizes(listOf(SizeEntry("shoes", "10.5", system = "us", scale = "mens"), SizeEntry("tops", "M")))
        assertEquals("PUT", calls.last().first)
        assertEquals(
            """{"values":{"sizes":[{"domain":"shoes","value":"10.5","system":"us","scale":"mens"},{"domain":"tops","value":"M"}]}}""",
            calls.last().third,
        )
    }

    @Test fun savedSearchesListSaveRemove() {
        val calls = ArrayList<Triple<String, String, String?>>()
        val req = Requester { m, u, b -> calls.add(Triple(m, u, b)); 200 to """{"queries":[{"id":"coats"}]}""" }
        val c = Bivrotha("pk", tmp(), "https://e", batchSize = 1, transport = Edge(), reader = ReadEdge(), requester = req)
        c.setConsent(Consent.GRANTED)
        assertEquals("coats", c.savedSearches().first()["id"])
        assertTrue(calls.last().second.contains("/standing-queries?k="))
        c.saveSearch("a b", mapOf("query" to "wool coat"))
        assertEquals("PUT", calls.last().first)
        assertTrue(calls.last().second.contains("/standing-queries/a%20b?k="))
        assertEquals("""{"query":"wool coat"}""", calls.last().third)
        c.removeSearch("a b")
        assertEquals("DELETE", calls.last().first)
    }

    @Test fun candidatesAndRemoved() {
        val body = RecommendRequest(candidates = listOf(mapOf("id" to "n", "brand" to "Nike", "size" to 10.5))).body("s1")
        assertEquals(listOf(mapOf("id" to "n", "brand" to "Nike", "size" to 10.5)), body["candidates"])
        val r = parseRecommendations("""{"recId":"r","items":[],"removed":[{"id":"v1","reason":"seen"}]}""")
        assertEquals(listOf(RemovedItem("v1", "seen")), r.removed)
    }
}
