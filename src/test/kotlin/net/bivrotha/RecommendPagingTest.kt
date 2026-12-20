package net.bivrotha

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * RC-50 paging and RC-58 mix: the typed request fields, the answer's `nextCursor`, `mix` and each
 * item's `strategy`, and `recommendationPages` (sdk/conformance.d/rc-p21.json, `requestsClient`).
 */
class RecommendPagingTest {
    private fun tmp() = Files.createTempDirectory("bvr").toFile().also { it.deleteRecursively() }

    private val pages = listOf(
        """{"recId":"r","strategy":"mix","mix":[{"strategy":"for_you","share":0.5,"served":1},{"strategy":"newest","share":0.5,"served":1,"fallback":"cold_start"}],""" +
            """"items":[{"id":"a","score":0.5,"strategy":"for_you"},{"id":"b","score":0.5,"strategy":"newest"}],"nextCursor":"c1"}""",
        """{"recId":"r","strategy":"mix","items":[{"id":"c","score":0.5,"strategy":"for_you"}],"nextCursor":"c2"}""",
        """{"recId":"r","strategy":"mix","items":[{"id":"d","score":0.5}]}""",
    )

    @Test fun pagesFollowTheCursorUntilItIsAbsent() {
        val bodies = ArrayList<Map<*, *>>()
        val reader = Reader { _, body ->
            val b = parseJson(body!!) as Map<*, *>
            bodies.add(b)
            200 to pages[when (b["cursor"]) { null -> 0; "c1" -> 1; else -> 2 }]
        }
        val c = Bivrotha("pk", tmp(), "https://e", transport = Edge(), reader = reader)
        c.setConsent(Consent.GRANTED)
        c.setPersonalization(true)
        val got = c.recommendationPages(RecommendRequest(slot = "grid", limit = 2, fields = listOf("price"))).toList()
        assertEquals(listOf(listOf("a", "b"), listOf("c"), listOf("d")), got.map { p -> p.items.map { it.id } })
        assertEquals("c1", got[0].nextCursor)
        assertNull(got[2].nextCursor)
        assertEquals(listOf("for_you", "newest"), got[0].items.map { it.strategy })
        assertEquals(
            listOf(RecommendMixServed("for_you", 0.5, 1), RecommendMixServed("newest", 0.5, 1, "cold_start")),
            got[0].mix,
        )
        assertEquals(3, bodies.size)
        assertEquals(true, bodies[0]["paging"])
        assertEquals("grid", bodies[0]["slot"])
        assertNotNull(bodies[0]["subject"])
        // a cursor continues its list: only limit, fields and cursor, never the subject
        for ((i, cursor) in listOf(1 to "c1", 2 to "c2")) {
            assertEquals(setOf("cursor", "limit", "fields"), bodies[i].keys)
            assertEquals(cursor, bodies[i]["cursor"])
            assertEquals(2.0, bodies[i]["limit"])
        }
    }

    @Test fun mixIsSentAsGiven() {
        val r = ReadEdge().apply { routes["/v1/recommend"] = """{"strategy":"mix","items":[]}""" }
        val c = Bivrotha("pk", tmp(), "https://e", transport = Edge(), reader = r)
        c.setConsent(Consent.GRANTED)
        c.recommendations(RecommendRequest(slot = "home", mix = listOf(
            RecommendMixEntry("for_you", 3.0), RecommendMixEntry("similar", 1.0, itemId = "sku-1"))))
        val mix = (parseJson(r.calls.last().second!!) as Map<*, *>)["mix"] as List<*>
        assertEquals(listOf("for_you", "similar"), mix.map { (it as Map<*, *>)["strategy"] })
        assertEquals(listOf(3.0, 1.0), mix.map { (it as Map<*, *>)["share"] })
        assertEquals("sku-1", (mix[1] as Map<*, *>)["itemId"])
        assertNull((mix[0] as Map<*, *>)["itemId"])
    }
}
