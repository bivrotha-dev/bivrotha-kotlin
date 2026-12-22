package net.bivrotha

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

// ---- webhook signature ----

/** The signature header of a webhook delivery or signed envelope. */
const val WEBHOOK_SIGNATURE_HEADER = "X-Bivrotha-Signature"

/** The largest clock difference [verifyWebhook] accepts by default, in seconds. */
const val DEFAULT_WEBHOOK_TOLERANCE_SECONDS = 300L

private fun webhookMac(secret: String, msg: String): String {
    val m = Mac.getInstance("HmacSHA256")
    m.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
    return m.doFinal(msg.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** The signature header value for [body] at unix time [unixSeconds]: `t=<unix>,v1=<hex hmac-sha256 of "<t>.<body>">`. */
fun signWebhook(secret: String, body: String, unixSeconds: Long): String =
    "t=$unixSeconds,v1=${webhookMac(secret, "$unixSeconds.$body")}"

/**
 * Whether [header] signs [body] and its timestamp is within [toleranceSeconds] (0 or less = 300) of
 * [nowSeconds]. Any v1 may match: while a secret is rotated the header carries one v1 per secret.
 * Verify against the raw body, before any JSON parsing.
 */
fun verifyWebhook(
    secret: String, body: String, header: String?, toleranceSeconds: Long = 0,
    nowSeconds: Long = System.currentTimeMillis() / 1000,
): Boolean {
    if (header == null) return false
    val tol = if (toleranceSeconds <= 0) DEFAULT_WEBHOOK_TOLERANCE_SECONDS else toleranceSeconds
    var ts: String? = null
    val v1s = mutableListOf<String>()
    for (p in header.split(",")) {
        val part = p.trim()
        val eq = part.indexOf('=')
        if (eq < 0) continue
        val k = part.substring(0, eq)
        val v = part.substring(eq + 1)
        if (k == "t") ts = v else if (k == "v1" && v.isNotEmpty()) v1s.add(v)
    }
    val t = ts?.toLongOrNull() ?: return false
    if (v1s.isEmpty() || abs(nowSeconds - t) > tol) return false
    val want = webhookMac(secret, "$ts.$body").toByteArray(Charsets.UTF_8)
    var ok = false
    for (v in v1s) ok = java.security.MessageDigest.isEqual(v.toByteArray(Charsets.UTF_8), want) || ok // constant time
    return ok
}

// ---- signed envelopes ----

/** The most envelopes one request carries (the edge answers 400 too_many past it). */
const val MAX_ENVELOPE_BATCH = 100

/** What became of one envelope of a batch. [status] is accepted, ignored or invalid; [lane] is "anonymous" when the consent lane counted the event and did not profile it. */
data class EnvelopeResult(
    val id: String,
    val status: String,
    val events: Int,
    val error: String? = null,
    val lane: String? = null,
    val reason: String? = null,
)

private val envelopeHttp by lazy { HttpClient.newHttpClient() }

private fun refused(status: Int, body: String): BivrothaException {
    val e = BivrothaException.from(status, body)
    val code = (runCatching { parseJson(body) as? Map<*, *> }.getOrNull()?.get("code") as? String)
    return if (e.code == null && code != null) BivrothaException(status, code, e.retryable, e.retryAfter) else e
}

/**
 * Sends 1 to [MAX_ENVELOPE_BATCH] envelopes in one request (one is posted as an object, more as an
 * array), signed with the source's [secret]. [ingestUrl] is the `ingestUrl` of `POST /integrations`.
 * A batch is not atomic: read the per-item results, one per envelope in request order. A single
 * envelope that the consent lane did not keep comes back with lane "anonymous". A refused request
 * (401, 400 too_many) throws [BivrothaException]; an empty or oversized batch is refused without a
 * request. [nowSeconds] defaults to the current time.
 */
fun sendEnvelopes(
    ingestUrl: String, secret: String, envelopes: List<Map<String, Any?>>,
    nowSeconds: Long = System.currentTimeMillis() / 1000, client: HttpClient = envelopeHttp,
): List<EnvelopeResult> {
    if (envelopes.isEmpty() || envelopes.size > MAX_ENVELOPE_BATCH) {
        throw BivrothaException(
            400, "too_many", false, null, "a batch holds 1 to $MAX_ENVELOPE_BATCH envelopes, got ${envelopes.size}")
    }
    val body = wireJson(if (envelopes.size == 1) envelopes[0] else envelopes)
    val req = HttpRequest.newBuilder(URI(ingestUrl)).timeout(Duration.ofSeconds(30))
        .header("content-type", "application/json")
        .header(WEBHOOK_SIGNATURE_HEADER, signWebhook(secret, body, nowSeconds))
        .POST(HttpRequest.BodyPublishers.ofString(body)).build()
    val res = client.send(req, HttpResponse.BodyHandlers.ofString())
    val text = res.body() ?: ""
    if (res.statusCode() !in 200..299) throw refused(res.statusCode(), text)
    val answer = runCatching { parseJson(text) as? Map<*, *> }.getOrNull() ?: emptyMap<String, Any?>() // an unreadable 2xx body is an answer with nothing in it
    val results = answer["results"] as? List<*>
    if (results != null) return results.filterIsInstance<Map<*, *>>().map {
        EnvelopeResult(
            it["id"] as? String ?: "", it["status"] as? String ?: "", (it["events"] as? Number)?.toInt() ?: 0,
            it["error"] as? String, it["lane"] as? String, it["reason"] as? String,
        )
    }
    val warn = (answer["warnings"] as? List<*>)?.firstOrNull() as? Map<*, *>
    return listOf(
        EnvelopeResult(
            envelopes[0]["id"] as? String ?: "", "accepted", (answer["accepted"] as? Number)?.toInt() ?: 0,
            lane = if (warn != null) "anonymous" else null, reason = warn?.get("code") as? String,
        ),
    )
}
