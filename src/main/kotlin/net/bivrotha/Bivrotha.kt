package net.bivrotha

import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.security.SecureRandom

enum class Consent { GRANTED, DENIED, UNKNOWN }

const val SDK_VERSION = "0.4.1"

/** What a batch send got back: the status, and (when the transport reads them) the body and Retry-After header. */
class TransportAnswer(val status: Int, val body: String = "", val retryAfterHeader: String? = null)

/**
 * POSTs a JSON body to url and returns the HTTP status; throws when offline. Override the headers
 * overload to forward extra headers (the app id); the default drops them. A transport that can also
 * read the answer overrides [send]; the default wraps [post], so a status-only transport keeps
 * working and the status alone decides the retry.
 */
fun interface Transport {
    fun post(url: String, body: String): Int
    fun post(url: String, body: String, headers: Map<String, String>): Int = post(url, body)
    fun send(url: String, body: String, headers: Map<String, String> = emptyMap()): TransportAnswer =
        TransportAnswer(post(url, body, headers))
}

/**
 * Reads a response (flags, features, recommendations): GET when body is null, else POST. Override
 * the headers overload to forward extra headers (the visitor token); the default drops them.
 */
fun interface Reader {
    fun send(url: String, body: String?): Pair<Int, String>
    fun send(url: String, body: String?, headers: Map<String, String>): Pair<Int, String> =
        send(url, body)
}

private val http by lazy { HttpClient.newHttpClient() }

private fun builder(url: String, headers: Map<String, String>): HttpRequest.Builder {
    val b = HttpRequest.newBuilder(URI(url)).header("content-type", "application/json")
    for ((k, v) in headers) b.header(k, v)
    return b
}

val defaultReader = object : Reader {
    override fun send(url: String, body: String?) = send(url, body, emptyMap())
    override fun send(url: String, body: String?, headers: Map<String, String>): Pair<Int, String> {
        val b = builder(url, headers)
        val req = if (body == null) b.GET().build()
            else b.POST(HttpRequest.BodyPublishers.ofString(body)).build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofString())
        return res.statusCode() to res.body()
    }
}

/** Any-method request (preferences PUT/DELETE): status and body. */
fun interface Requester {
    fun request(method: String, url: String, body: String?): Pair<Int, String>
    fun request(
        method: String, url: String, body: String?, headers: Map<String, String>,
    ): Pair<Int, String> = request(method, url, body)
}

val defaultRequester = object : Requester {
    override fun request(method: String, url: String, body: String?) =
        request(method, url, body, emptyMap())
    override fun request(
        method: String, url: String, body: String?, headers: Map<String, String>,
    ): Pair<Int, String> {
        val pub = if (body == null) HttpRequest.BodyPublishers.noBody()
            else HttpRequest.BodyPublishers.ofString(body)
        val req = builder(url, headers).method(method, pub).build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofString())
        return res.statusCode() to res.body()
    }
}

/** [code] is the edge's error code when it sent one, e.g. 403 `server_only` (a public key named a known user). */
open class BivrothaException(
    val status: Int,
    val code: String? = null,
    /** The body's own answer, else true for 408, 429 and 5xx. */
    val retryable: Boolean = status == 408 || status == 429 || status >= 500,
    /** Seconds to wait: the body's retryAfter, else the Retry-After header; null when neither. */
    val retryAfter: Int? = null,
    /** What the server (or the SDK, for a refusal made before a request) said, same wording as the other SDKs. */
    val detail: String? = null,
) : Exception("bivrotha: status $status" + (code?.let { " $it" } ?: "") + (detail?.let { ": $it" } ?: "")) {
    companion object {
        /** The error for a non-2xx answer; [body] is the raw response text (any non-JSON text is fine). */
        fun from(status: Int, body: String, retryAfterHeader: String? = null): BivrothaException {
            val obj = runCatching { parseJson(body) as? Map<*, *> }.getOrNull()
            val wait = listOf((obj?.get("retryAfter") as? Number)?.toInt(), retryAfterHeader?.trim()?.toIntOrNull())
                .firstOrNull { it != null && it > 0 }
            val byStatus = status == 408 || status == 429 || status >= 500
            if (status == 429 && obj?.get("error") == "quota_exceeded") return QuotaExceededException(
                status, wait, obj?.get("meter") as? String ?: "", obj?.get("scope") as? String ?: "",
                (obj?.get("limit") as? Number)?.toInt() ?: 0, (obj?.get("used") as? Number)?.toInt() ?: 0,
                obj?.get("resetsAt") as? String ?: "", obj?.get("upgradeUrl") as? String ?: "")
            return BivrothaException(
                status, obj?.get("error") as? String, obj?.get("retryable") as? Boolean ?: byStatus, wait)
        }
    }
}

/** A 429 `quota_exceeded` (OP-45): the plan's quota is used up until [resetsAt]. Never retryable, whatever an older server's body says. */
class QuotaExceededException(
    status: Int,
    retryAfter: Int?,
    val meter: String,
    /** `plan` or `dev_allowance`. */
    val scope: String,
    val limit: Int,
    val used: Int,
    /** RFC 3339 time the quota is back. */
    val resetsAt: String,
    val upgradeUrl: String,
) : BivrothaException(status, "quota_exceeded", false, retryAfter)

/**
 * One entry of the `sizes` preference (PF-72): a size in one garment domain. At most 100 entries,
 * none twice. `domain` is shoes (or footwear), tops, bottoms, dresses or outerwear; `value` is the
 * size as written in its system (1 to 32 characters); `system` is us, uk, eu, fr, it, jp, au, intl,
 * alpha, cm, in or mondopoint (without one the catalog's or org's system is assumed); `scale` is
 * mens, womens, kids or unisex. `width` and `length` are kept, not compared.
 */
data class SizeEntry(
    val domain: String,
    val value: String,
    val system: String? = null,
    val scale: String? = null,
    val width: String? = null,
    val length: String? = null,
) {
    internal fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>("domain" to domain, "value" to value).also {
        system?.let { v -> it["system"] = v }
        scale?.let { v -> it["scale"] = v }
        width?.let { v -> it["width"] = v }
        length?.let { v -> it["length"] = v }
    }
}

/** [value]: typed payload (String, Double, Boolean, List or Map); null = the variant key. */
data class Variant(val key: String, val weight: Double, val value: Any? = null)

/** [attr]: `audience`, `environment`, `subject` or `trait.<name>`. */
data class Condition(val attr: String, val op: String, val value: Any? = null)

/** All conditions must match; then [variant] for everyone, else a [rolloutPct] weighted split. */
data class Rule(
    val conditions: List<Condition> = emptyList(),
    val variant: String? = null,
    val rolloutPct: Double? = null,
    val id: String? = null,
)

/** Flags ruleset v2 (docs/flags.md); mirrors engine/crates/experiment `Flag`. */
data class Flag(
    val key: String,
    val enabled: Boolean,
    val defaultVariant: String,
    val variants: List<Variant>,
    val audience: String? = null,
    val rolloutPct: Double? = null,
    val type: String = "string",
    val rules: List<Rule> = emptyList(),
    val environments: List<String> = emptyList(),
    val startAt: String? = null,
    val endAt: String? = null,
    /** AJ-83: raised each time an experiment on the flag starts or resumes; part of the exposure memory's key. */
    val epoch: Long = 0,
)

/** [exposure] is true only for a random assignment: one `$exposure` event is due. */
data class FlagDecision(val variant: String, val value: Any?, val exposure: Boolean)

/** [subject]: the account id once known (sticky across devices), else the anonymous id. */
data class FlagContext(
    val subject: String,
    val personalization: Boolean = true,
    val segments: List<String> = emptyList(),
    val traits: Map<String, Any?> = emptyMap(),
    val environment: String? = null,
    /** Unix ms for the schedule check; null skips it. */
    val now: Long? = null,
)
data class RecReason(
    val code: String?,
    val text: String?,
    val itemId: String?,
    /** The followed owner behind a `followed_owner` reason. */
    val owner: String? = null,
)
data class RecItem(
    val id: String,
    val score: Double,
    val reason: RecReason? = null,
    /** Catalog fields as returned (title, url, image, price, currency, ...). */
    val fields: Map<String, Any?> = emptyMap(),
    /** Blended answers (RC-58): the component (strategy) that supplied this item. */
    val strategy: String? = null,
)

/** One component of a [RecommendRequest.mix]: the shares are relative and normalised to sum to 1. */
data class RecommendMixEntry(
    val strategy: String,
    /** Greater than 0. */
    val share: Double,
    /** Anchor item of this component alone. */
    val itemId: String? = null,
    /** Anchor items of this component alone (at most 50). */
    val itemIds: List<String>? = null,
    /** Segment of this component alone (popular_in_segment). */
    val segmentId: String? = null,
) {
    internal fun body(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "strategy" to strategy, "share" to share, "itemId" to itemId, "itemIds" to itemIds, "segmentId" to segmentId,
    ).filterValues { it != null }
}

/** What one component of a blended answer served. */
data class RecommendMixServed(
    val strategy: String,
    val share: Double,
    val served: Int,
    /** Why it served nothing: `no_subject`, `no_consent`, `cold_start`, `unknown_item` ... */
    val fallback: String? = null,
)

/** The recommend response. Send [recId] with recommendation_shown / clicked / converted. */
data class Recommendations(
    val recId: String?,
    val strategy: String?,
    val fallback: String?,
    val items: List<RecItem>,
    /** Re-rank mode: candidates you sent that were left out, and why (seen, viewed, purchased, ...). */
    val removed: List<RemovedItem> = emptyList(),
    /** The experiment arm that produced the list, when the slot runs an experiment. */
    val variant: String? = null,
    /** False when the list was built without the person's profile (no consent, or no signal). */
    val personalized: Boolean? = null,
    /** Paged answers (RC-50): the cursor of the next page (send it as `cursor`); null on the last page. */
    val nextCursor: String? = null,
    /** Blended answers (RC-58): how many items each component served. */
    val mix: List<RecommendMixServed>? = null,
)

data class RemovedItem(val id: String, val reason: String)

/** The one recommend body (docs/recommendations.md). Every field is optional. */
data class RecommendRequest(
    val slot: String? = null,
    val catalog: String? = null,
    val strategy: String? = null,
    val itemId: String? = null,
    val segmentId: String? = null,
    val candidateIds: List<String>? = null,
    /** Re-rank with attributes: maps of id, brand, size, category, price (number or amount/currency), ... */
    val candidates: List<Map<String, Any?>>? = null,
    val seenIds: List<String>? = null,
    /** Sent as-is: see docs/recommendations.md section 6. */
    val filters: Map<String, Any?>? = null,
    val rules: Map<String, Any?>? = null,
    val limit: Int? = null,
    val purpose: String? = null,
    val fields: List<String>? = null,
    /**
     * `true` stores the whole ranked list (up to 1000 items) for 30 minutes after its last read and
     * answers `nextCursor` (RC-50); send it as [cursor] for the next page, or use [Bivrotha.recommendationPages].
     * Not with [candidateIds], [candidates] or a [mix].
     */
    val paging: Boolean? = null,
    /** The `nextCursor` of an earlier paged answer: the next [limit] items of the same list. Only [limit] and [fields] may accompany it; an expired list answers 410 `cursor_expired`. */
    val cursor: String? = null,
    /** Blend 2 to 5 strategies into one list (RC-58), interleaved by `share`. Not with [strategy], [candidateIds] or [candidates]. The answer's strategy is `mix`. */
    val mix: List<RecommendMixEntry>? = null,
    /** Paid candidates placed at fixed positions among the organic items (RC-69): `{candidates: [{id, bid}], positions, minRelevance, max}`. Placed items answer `sponsored: true` and reason `sponsored`; always show the Sponsored label. */
    val sponsored: Map<String, Any?>? = null,
    /** RC-62, `visually_similar`: rank against this instead of the anchor's stored vector: `{space?, values?, text?}`: `values` (exactly the space's dimension) or `text` (a computed space). */
    val vector: Map<String, Any?>? = null,
) {
    internal fun body(subject: String?): Map<String, Any?> = linkedMapOf<String, Any?>(
        "subject" to subject, "slot" to slot, "catalog" to catalog, "strategy" to strategy,
        "itemId" to itemId, "segmentId" to segmentId, "candidateIds" to candidateIds, "candidates" to candidates, "seenIds" to seenIds,
        "filters" to filters, "rules" to rules, "limit" to limit, "purpose" to purpose, "fields" to fields,
        "paging" to paging, "cursor" to cursor, "mix" to mix?.map { it.body() }, "sponsored" to sponsored,
        "vector" to vector,
    ).filterValues { it != null }
}

internal fun parseRecommendations(body: String): Recommendations {
    val m = parseJson(body) as? Map<*, *> ?: emptyMap<String, Any?>()
    val items = (m["items"] as? List<*>).orEmpty().mapNotNull {
        val i = it as? Map<*, *> ?: return@mapNotNull null
        val id = (i["id"] ?: i["itemId"]) as? String ?: return@mapNotNull null
        val r = i["reason"] as? Map<*, *>
        RecItem(
            id, (i["score"] as? Double) ?: 0.0, // protojson omits zero doubles
            r?.let { RecReason(it["code"] as? String, it["text"] as? String, it["itemId"] as? String, it["owner"] as? String) },
            i.entries.filter { e -> e.key !in setOf("id", "itemId", "score", "reason", "strategy") }
                .associate { e -> e.key.toString() to e.value },
            i["strategy"] as? String,
        )
    }
    val str = { k: String -> m[k] as? String }
    val removed = (m["removed"] as? List<*>).orEmpty().mapNotNull {
        val r = it as? Map<*, *> ?: return@mapNotNull null
        RemovedItem(r["id"] as? String ?: return@mapNotNull null, r["reason"] as? String ?: "")
    }
    val mix = (m["mix"] as? List<*>)?.mapNotNull {
        val c = it as? Map<*, *> ?: return@mapNotNull null
        RecommendMixServed(
            c["strategy"] as? String ?: return@mapNotNull null, (c["share"] as? Number)?.toDouble() ?: 0.0,
            (c["served"] as? Number)?.toInt() ?: 0, c["fallback"] as? String,
        )
    }
    return Recommendations(
        str("recId"), str("strategy"), str("fallback"), items, removed, str("variant"), m["personalized"] as? Boolean,
        str("nextCursor"), mix,
    )
}

/** JSON for nested maps and lists (request bodies); event attributes stay flat. */
internal fun deepJson(v: Any?): String = when (v) {
    is Map<*, *> ->
        v.entries.joinToString(",", "{", "}") { "${js(it.key.toString())}:${deepJson(it.value)}" }
    is Iterable<*> -> v.joinToString(",", "[", "]") { deepJson(it) }
    else -> value(v)
}

val defaultTransport = object : Transport {
    override fun post(url: String, body: String): Int = send(url, body).status
    override fun post(url: String, body: String, headers: Map<String, String>): Int = send(url, body, headers).status
    override fun send(url: String, body: String, headers: Map<String, String>): TransportAnswer {
        val res = http.send(
            builder(url, headers).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        return TransportAnswer(res.statusCode(), res.body(), res.headers().firstValue("retry-after").orElse(null))
    }
}

/**
 * Zero-dependency mobile client. Consent starts UNKNOWN: events wait in memory only, nothing
 * touches disk or network. DENIED drops events; GRANTED persists the queue (one JSON event per
 * line) and sends batches. Feed the Play consent result into [setConsent]. On Android pass
 * context.filesDir as [dir].
 */
class Bivrotha(
    private val propertyKey: String,
    private val dir: File,
    endpoint: String = "https://edge.bivrotha.com",
    private val batchSize: Int = 20,
    private val maxQueue: Int = 500,
    private val transport: Transport = defaultTransport,
    private val reader: Reader = defaultReader,
    /**
     * Shared-device protection (ID-4): at most this many accounts are linked to one anonymous id;
     * an account beyond the cap gets a fresh anonymous id first. 0 = no cap. A remote
     * `maxAccountsPerDevice` from [refreshConfig] wins.
     */
    val maxAccountsPerDevice: Int = 3,
    private val requester: Requester = defaultRequester,
    /**
     * The app's package name, sent as `X-Bivrotha-App` on every request to the edge (EV-70) so a
     * public source that lists app ids accepts it. On Android pass `context.packageName`.
     */
    private val appId: String? = null,
    /** The typed app context (EV-21): surface, app, os, device, screen. Default [HostInfo.detect] (no Android Context). */
    private val host: HostInfo = HostInfo.detect(),
    /** The host app's own session id (EV-22); the SDK then keeps and rolls none and sends this as `context.sessionId`. */
    private val sessionId: (() -> String)? = null,
    /**
     * Inactivity after which events get a new `context.sessionId`. Default 30 minutes. The property's
     * `sessionTimeoutSeconds` (event policy, served by [refreshConfig]) overrides it.
     */
    private val sessionTimeoutMs: Long = 30 * 60_000L,
    /**
     * Returns the W3C `traceparent` to attach to the event being tracked (DX-107), for example from your
     * tracer's active span, or null for none. Called once per event; an invalid value is not sent.
     */
    private val traceparent: (() -> String?)? = null,
    /** Returns the connection type for `context.network.type` (wifi, cellular, ethernet, offline, other), or null. */
    private val network: (() -> String?)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Write proof (EV-23): returns the visitor token your backend minted for this anonymous id, or null. */
    private val visitorTokenProvider: ((String) -> String?)? = null,
    /**
     * App life-cycle events the SDK sends itself (EV-48): on Android, when `androidx.lifecycle:lifecycle-process`
     * is on the classpath, `app_installed` / `app_updated`, `app_opened` (cold, then on every return to
     * the foreground) and `app_backgrounded`. False leaves them to [AppLifecycle] and the manual calls.
     */
    val autoLifecycle: Boolean = true,
) {
    init {
        // Credential kind by prefix (DX-11): never print the key.
        if (propertyKey.startsWith("bvk_") || propertyKey.startsWith("bvpat_"))
            throw BivrothaException(0, "secret_key_in_client")
        if (!propertyKey.startsWith("bvp_"))
            java.util.logging.Logger.getLogger("bivrotha").warning("propertyKey should start with bvp_")
    }

    private val endpoint = endpoint.trimEnd('/')
    private val queueFile get() = File(dir, "bvr_q.jsonl")
    private val idFile get() = File(dir, "bvr_aid")
    private val pzFile get() = File(dir, "bvr_pz")
    private val accFile get() = File(dir, "bvr_acc")
    private var remoteCap: Int? = null
    private var status = Consent.UNKNOWN
    private var retryNotBefore = 0L
    private var quotaWarned = false
    private var personalizationOn = false
    private val mem = ArrayList<String>()
    private var anon = uuidv7()
    private var accountId: String? = null
    @Volatile private var visitorToken: String? = null

    /**
     * Sets the visitor token (PRO-6) your server minted for this app's anonymous id with
     * POST /v1/visitor-tokens. It is sent as X-Bivrotha-Visitor on profile, preference, feature, lookalike
     * calls; the edge refuses those calls from a public key without one. Null clears it.
     */
    fun setVisitorToken(token: String?) { visitorToken = token }

    private fun appHeaders(): Map<String, String> =
        if (appId.isNullOrEmpty()) emptyMap() else mapOf("X-Bivrotha-App" to appId)

    private fun visitorHeaders(): Map<String, String> =
        appHeaders() + (visitorToken?.let { mapOf("X-Bivrotha-Visitor" to it) } ?: emptyMap())
    private var screenName: String? = null
    private var lastPush: Pair<String, String>? = null
    private var flagDoc: Map<String, Flag>? = null
    private var flagEnv: String? = null
    private val exposed = HashSet<String>()
    private var groupId: String? = null
    private var killed = false
    private var sid: String? = null
    private var sidAt = 0L
    private var remoteSessionSeconds: Int? = null
    private var campaign: Map<String, String>? = null
    private var pendingVersion: Pair<String, String>? = null
    private val verFile get() = File(dir, "bvr_ver")
    private var coldOpened = false
    private var autoLife: AppLifecycle? = null

    /** True once, for the first foreground of this client: the cold `app_opened`. */
    @Synchronized internal fun takeCold(): Boolean { val c = !coldOpened; coldOpened = true; return c }

    /** A client has one wiring: the app's own [AppLifecycle] switches the automatic one off. */
    internal fun supersedeAuto(l: AppLifecycle) { if (l !== autoLife) autoLife?.off = true }

    val consent: Consent @Synchronized get() = status
    val personalization: Boolean @Synchronized get() = personalizationOn

    /** The id the edge knows this user by: the account id once identified, else the anonymous id. */
    val subjectId: String @Synchronized get() = accountId ?: anon

    @Synchronized
    fun setConsent(s: Consent) {
        val was = status
        status = s
        if (s == Consent.GRANTED && was != Consent.GRANTED) {
            dir.mkdirs()
            if (idFile.exists()) anon = idFile.readText() else idFile.writeText(anon)
            if (pzFile.exists()) personalizationOn = true
            save(load() + mem)
            mem.clear()
            storeVersion()
            flush()
        } else if (s != Consent.GRANTED && was == Consent.GRANTED) {
            mem.clear()
            personalizationOn = false
            flagDoc = null
            queueFile.delete()
            idFile.delete()
            pzFile.delete()
            accFile.delete()
            verFile.delete()
            pendingVersion = null
            // revoke notice carries no profile data and is never stored
            runCatching { post(listOf(make("consent.revoke", emptyMap()))) }
        }
        if (s == Consent.DENIED) mem.clear()
    }

    /** Grants or withdraws the personalization purpose (flags, features, recommendations). */
    @Synchronized
    fun setPersonalization(on: Boolean) {
        personalizationOn = on
        if (!on) flagDoc = null
        if (status != Consent.GRANTED) return
        if (on) { dir.mkdirs(); pzFile.writeText("1") } else pzFile.delete()
    }

    /** Records a screen view (attributes.screen, plus the previous screen as attributes.from). */
    @Synchronized
    fun screen(name: String, attrs: Map<String, Any?> = emptyMap()) {
        val from = screenName
        screenName = name
        track("screen_view", attrs + mapOf("screen" to name) + (if (from != null) mapOf("from" to from) else emptyMap()))
    }

    /** Records the FCM registration token so journeys can reach this install; sent only after consent. */
    @Synchronized
    fun setPushToken(token: String, provider: String = "fcm") {
        lastPush = token to provider
        track("\$push_token", mapOf("provider" to provider, "token" to token))
    }

    /** Switches the token last given to [setPushToken] off (false) or on (true); the token is kept. Nothing is sent before a token was registered. */
    @Synchronized
    fun setPushSubscribed(subscribed: Boolean) {
        val (token, provider) = lastPush ?: return
        track("\$push_token", mapOf("provider" to provider, "token" to token, "subscribed" to subscribed))
    }

    /** Reports `push_opened` from the notification's data map (the keys Bivrotha put there). Returns false, sending nothing, for a notification Bivrotha did not send. */
    fun trackPushOpened(data: Map<String, Any?>): Boolean {
        val id = data["bivrotha_message_id"] as? String ?: return false
        val a = mutableMapOf<String, Any?>("message_id" to id)
        (data["journey_id"] as? String)?.let { a["journey_id"] = it }
        (data["step"] as? String)?.let { a["step"] = it }
        track("push_opened", a)
        return true
    }

    /** The notification's data map in the shapes the push libraries hand over: the first map that holds `bivrotha_message_id`. */
    private fun pushData(p: Any?): Map<*, *>? {
        val queue = arrayListOf<Any?>(p)
        var i = 0
        while (i < queue.size && i < 8) {
            val m = queue[i++] as? Map<*, *> ?: continue
            if (m["bivrotha_message_id"] is String) return m
            for (k in listOf("data", "userInfo", "response", "notification", "request", "content")) m[k]?.let { queue.add(it) }
        }
        return null
    }

    private fun pushAttrs(d: Map<*, *>): MutableMap<String, Any?> {
        val a = mutableMapOf<String, Any?>("message_id" to d["bivrotha_message_id"])
        for (k in listOf("campaign_id", "journey_id")) (d[k] as? String)?.takeIf { it.isNotEmpty() }?.let { a[k] = it }
        return a
    }

    /**
     * Reports that a notification reached the device: `push_received` with the message, campaign and
     * journey ids Bivrotha put in its data (`channel: "push"`). Pass the FCM `RemoteMessage.data` map
     * (or a map holding it). Returns false, sending nothing, for a notification Bivrotha did not send.
     */
    fun pushReceived(payload: Any?): Boolean {
        val d = pushData(payload) ?: return false
        track("push_received", pushAttrs(d) + mapOf("channel" to "push"))
        return true
    }

    /**
     * Reports that the person opened the app from a notification: `push_opened` with the message,
     * campaign and journey ids (and [action] when one of its buttons was pressed), then `app_opened`
     * with `from: "push"`. Returns false, sending nothing, for a notification Bivrotha did not send.
     */
    @Synchronized
    fun pushOpened(payload: Any?, action: String? = null): Boolean {
        val d = pushData(payload) ?: return false
        val a = pushAttrs(d)
        if (!action.isNullOrEmpty()) a["action"] = action
        track("push_opened", a)
        track("app_opened", mapOf("from" to "push"))
        return true
    }

    /**
     * First start of this install -> `app_installed`; a different version or build than the last
     * start -> `app_updated {previous_version, previous_build}`. The version and build default to
     * [host] and are kept in [dir] once consent is granted (until then in memory). Returns
     * "installed", "updated" or null.
     */
    @Synchronized
    fun trackInstallOrUpdate(version: String? = host.appVersion, build: String? = host.appBuild): String? {
        val ver = version.orEmpty()
        val bld = build.orEmpty()
        if (ver.isEmpty() && bld.isEmpty()) return null // nothing to compare: say nothing
        val last = runCatching { verFile.readText().split("\n") }.getOrNull()
        var sent: String? = null
        if (last == null) {
            track("app_installed")
            sent = "installed"
        } else if (last.getOrElse(0) { "" } != ver || last.getOrElse(1) { "" } != bld) {
            val a = linkedMapOf<String, Any?>()
            last.getOrNull(0)?.takeIf { it.isNotEmpty() }?.let { a["previous_version"] = it }
            last.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { a["previous_build"] = it }
            track("app_updated", a)
            sent = "updated"
        }
        pendingVersion = ver to bld
        storeVersion()
        return sent
    }

    /** Writes the version seen at start once consent is granted. */
    private fun storeVersion() {
        val p = pendingVersion ?: return
        if (status != Consent.GRANTED) return
        pendingVersion = null
        dir.mkdirs()
        verFile.writeText(p.first + "\n" + p.second)
    }

    /** Tracks `deep_link_opened` with utm_* attribution (pass intent.data); the rest of the query is never sent. */
    @Synchronized
    fun openUrl(url: String) {
        val a = attribution(url)
        val c = linkedMapOf("source" to "utm_source", "medium" to "utm_medium", "name" to "utm_campaign",
            "term" to "utm_term", "content" to "utm_content")
            .mapNotNull { (k, u) -> (a[u] as? String)?.let { k to it.take(128) } }.toMap()
        if (c.isNotEmpty()) campaign = c
        track("deep_link_opened", a)
    }

    @Synchronized
    fun track(name: String, attrs: Map<String, Any?> = emptyMap(), traceparent: String? = null) {
        if (killed) return // remote kill switch: not even held
        val e = make(name, attrs, traceparent)
        when (status) {
            Consent.DENIED -> {}
            Consent.UNKNOWN -> { mem.add(e); while (mem.size > maxQueue) mem.removeAt(0) }
            Consent.GRANTED -> {
                val q = (load() + e).takeLast(maxQueue)
                save(q)
                if (q.size >= batchSize) flush()
            }
        }
    }

    @Synchronized
    fun identify(id: String) {
        if (id != accountId) deviceAccount(id)
        accountId = id
        track("identify")
    }

    /** Accounts linked to this device (one per line); past the cap: a fresh anonymous id (ID-4). */
    private fun deviceAccount(id: String) {
        val granted = status == Consent.GRANTED
        var list = if (granted && accFile.exists()) accFile.readLines().filter { it.isNotBlank() } else emptyList()
        if (id in list) return
        val cap = remoteCap ?: maxAccountsPerDevice
        if (cap > 0 && list.size >= cap) {
            anon = uuidv7(); flagDoc = null; exposed.clear()
            if (granted) idFile.writeText(anon)
            list = list.takeLast(cap - 1) // forget the oldest so the list stays at the cap
        }
        if (granted) { dir.mkdirs(); accFile.writeText((list + id).joinToString("\n")) }
    }

    /** Links a previous id (for example a pre-login anonymous id) to the current subject. */
    fun alias(previousId: String) = track("alias", mapOf("previousId" to previousId))

    /** Associates the user with a group (company, store, team); later events carry `$group_id`. */
    @Synchronized
    fun group(id: String, traits: Map<String, Any?> = emptyMap()) {
        groupId = id
        track("group", traits + mapOf("groupId" to id))
    }

    /** App lifecycle: call on foreground (`cold` on first launch). See [AppLifecycle]. */
    fun appOpened(cold: Boolean = false) = track("app_opened", mapOf("cold" to cold))

    /** App lifecycle: call when the app leaves the foreground; tracks and flushes. */
    @Synchronized
    fun appBackgrounded() { track("app_backgrounded"); flush() }

    /**
     * Fetches the property's remote SDK config. `enabled: false` is the kill switch: queued
     * events are purged and nothing is tracked until a later config re-enables it.
     */
    @Synchronized
    fun refreshConfig(): Map<String, Any?> {
        val (code, body) = reader.send("$endpoint${Routes.SDK_CONFIG}?k=$k", null, appHeaders())
        if (code !in 200..299) throw BivrothaException(code)
        @Suppress("UNCHECKED_CAST")
        val cfg = parseJson(body) as? Map<String, Any?> ?: emptyMap()
        killed = cfg["enabled"] == false
        remoteCap = (cfg["maxAccountsPerDevice"] as? Number)?.toInt()
        remoteSessionSeconds = (cfg["sessionTimeoutSeconds"] as? Number)?.toInt()?.takeIf { it > 0 }
        if (killed) { mem.clear(); queueFile.delete() }
        return cfg
    }

    @Synchronized
    fun reset() {
        groupId = null
        sid = null; campaign = null
        accountId = null; anon = uuidv7(); mem.clear(); queueFile.delete(); flagDoc = null; exposed.clear()
        if (status == Consent.GRANTED) idFile.writeText(anon)
    }

    /** At-least-once: a batch leaves the disk queue only after a 2xx or a permanent 4xx. */
    @Synchronized
    fun flush() {
        if (status != Consent.GRANTED) return
        // the server asked for a wait (Retry-After / retryAfter): nothing leaves before it passes
        if (System.currentTimeMillis() < retryNotBefore) return
        while (true) {
            val q = load()
            if (q.isEmpty()) return
            val batch = q.take(batchSize)
            val ans = try { send(batch) } catch (_: Exception) { return }
            if (ans.status !in 200..299) {
                val quota = BivrothaException.from(ans.status, ans.body, ans.retryAfterHeader) as? QuotaExceededException
                if (quota != null) {
                    // OP-45: keep the queue, send nothing until resetsAt (one flush after it goes out)
                    val at = runCatching { java.time.Instant.parse(quota.resetsAt).toEpochMilli() }.getOrNull()
                    if (at != null && at > System.currentTimeMillis()) retryNotBefore = at
                    if (!quotaWarned) {
                        quotaWarned = true
                        java.util.logging.Logger.getLogger("bivrotha")
                            .warning("the plan's quota is used up; events are kept and sending stops until the quota resets")
                    }
                    return
                }
                // An answer that is not retryable (the body says so; else a 4xx other than 408/429) is permanent: drop it.
                val err = BivrothaException.from(ans.status, ans.body, ans.retryAfterHeader)
                // a refusal of the write proof keeps the events for the next flush (EV-23)
                if (ans.status < 400 || err.retryable || (visitorTokenProvider != null && visitorRefused(ans))) {
                    err.retryAfter?.let { retryNotBefore = System.currentTimeMillis() + it * 1000L }
                    return
                }
            }
            retryNotBefore = 0
            save(load().drop(batch.size))
        }
    }

    private fun canPersonalize() = status == Consent.GRANTED && personalizationOn

    private val k get() = URLEncoder.encode(propertyKey, "UTF-8")

    /**
     * Flag decision for [key], evaluated locally (ruleset v2: ordered rules, typed values,
     * schedule, environment). Bucketed by the account id once identified, so the variant follows
     * the person across devices (FLG-3). Fails closed to [fallback] without personalization consent.
     */
    @Synchronized
    fun decision(
        key: String,
        segments: List<String> = emptyList(),
        traits: Map<String, Any?> = emptyMap(),
        fallback: String = "control",
    ): FlagDecision {
        val miss = FlagDecision(fallback, fallback, false)
        if (!canPersonalize()) return miss
        val doc = flagDoc ?: try {
            val (code, body) = reader.send("$endpoint${Routes.FLAGS}?k=$k", null, appHeaders())
            if (code !in 200..299) return miss
            val (env, flags) = parseFlagDoc(body)
            flagEnv = env
            flags.also { flagDoc = it }
        } catch (_: Exception) {
            return miss // a flag read must never crash the app
        }
        val flag = doc[key] ?: return miss
        val subject = subjectId
        val ctx = FlagContext(subject, true, segments, traits, flagEnv, System.currentTimeMillis())
        val d = Flags.evaluate(flag, ctx)
        if (d.exposure && exposed.add("$key\u0000${d.variant}\u0000$subject\u0000${flag.epoch}")) {
            track("\$exposure", mapOf("flag" to key, "variant" to d.variant))
        }
        return d
    }

    /** Variant key for [key]; see [decision]. */
    fun variant(
        key: String,
        segments: List<String> = emptyList(),
        traits: Map<String, Any?> = emptyMap(),
        fallback: String = "control",
    ): String = decision(key, segments, traits, fallback).variant

    /** Typed value (FLG-5): [fallback] without consent, for an unknown flag or another type. */
    inline fun <reified T> value(
        key: String,
        fallback: T,
        segments: List<String> = emptyList(),
        traits: Map<String, Any?> = emptyMap(),
    ): T {
        val miss = "\u0000miss"
        val d = decision(key, segments, traits, miss)
        if (d.variant == miss) return fallback
        return d.value as? T ?: fallback
    }

    /** Re-reads the flag document on the next [variant] call. */
    @Synchronized
    fun refreshFlags() { flagDoc = null }

    /** Profile features matching any glob (e.g. "affinity:*"); empty without personalization consent. */
    fun features(patterns: List<String>): Map<String, Double> {
        val sid = synchronized(this) { if (!canPersonalize()) return emptyMap(); subjectId }
        val path = URLEncoder.encode(sid, "UTF-8").replace("+", "%20")
        val (code, body) = reader.send(
            "$endpoint/v1/profiles/$path/features?k=$k&purpose=personalization" +
                patterns.joinToString("") { "&keys=" + URLEncoder.encode(it, "UTF-8") }, null,
            visitorHeaders())
        if (code !in 200..299) throw BivrothaException(code)
        val out = LinkedHashMap<String, Double>()
        for (f in ((parseJson(body) as? Map<*, *>)?.get("features") as? List<*>).orEmpty()) {
            val m = f as? Map<*, *> ?: continue
            val key = m["key"] as? String ?: continue
            // protojson omits zero-valued doubles
            if (patterns.any { Flags.globMatch(it, key) }) out[key] = (m["value"] as? Double) ?: 0.0
        }
        return out
    }

    /**
     * The one recommend body (docs/recommendations.md). Without consent nothing is sent and the result
     * is empty; with consent but no personalization the subject is left out, so the edge answers
     * non-personally (trending, then popular).
     */
    fun recommendations(q: RecommendRequest): Recommendations {
        val subject = synchronized(this) {
            if (status != Consent.GRANTED) {
                return Recommendations(null, null, "no_consent", emptyList(), personalized = false)
            }
            // a cursor continues its list: the person is the one it was issued for
            if (personalizationOn && q.cursor == null) subjectId else null
        }
        val (code, body) = reader.send("$endpoint${Routes.RECOMMEND}?k=$k", deepJson(q.body(subject)), appHeaders())
        if (code !in 200..299) throw BivrothaException(code)
        return parseRecommendations(body)
    }

    /**
     * Pages through one ranked list (RC-50): sends [q] with `paging = true`, then each page's `nextCursor`
     * (with `limit` and `fields`), and yields every page until the last. `limit` (1 to 100) is the page
     * size, so a list reaches up to 1000 items. Lazy: a page is fetched when the sequence asks for it.
     */
    fun recommendationPages(q: RecommendRequest = RecommendRequest()): Sequence<Recommendations> = sequence {
        var page = recommendations(q.copy(paging = true, cursor = null))
        yield(page)
        while (true) {
            val next = page.nextCursor ?: break
            page = recommendations(RecommendRequest(cursor = next, limit = q.limit, fields = q.fields))
            yield(page)
        }
    }

    /** The same call as [recommendations], under its earlier name. */
    fun recommend(q: RecommendRequest): Recommendations = recommendations(q)

    /**
     * Re-ranks candidate item ids for this user (`candidateIds` mode); empty without personalization.
     * Returns `recommendations(...).items`: use [recommendations] for `recId`, `strategy`, `variant`,
     * `fallback`, `personalized` and `removed`.
     */
    fun recommend(candidateIds: List<String>, limit: Int = 6): List<RecItem> {
        if (synchronized(this) { !canPersonalize() }) return emptyList()
        return recommendations(RecommendRequest(candidateIds = candidateIds, limit = limit)).items
    }

    /**
     * What users like this one went on to do (POST /v1/lookalike, docs/lookalikes.md): aggregates
     * over at least 50 similar past users, never ids. [context] is the first request and session
     * (referrer, utm, userAgent, landingUrl, localHour, events); [options] may hold subject,
     * consent, scope, outcomes and explain. Nothing is attached for you: without subject and
     * consent this is an anonymous, context-only query.
     */
    fun lookalike(context: Map<String, Any?>? = null, options: Map<String, Any?> = emptyMap()): Map<*, *> =
        postJson(Routes.LOOKALIKE, options + ("context" to context))

    /** Similarity to a seed (segment, audience, list, `best_customers`): score, percentile. */
    fun lookalikeScore(seed: String, options: Map<String, Any?> = emptyMap()): Map<*, *> {
        require(seed.isNotEmpty()) { "lookalikeScore: seed is required" }
        return postJson(Routes.LOOKALIKE_SCORE, mapOf("seed" to seed) + options)
    }

    /**
     * App-to-web handoff: [forUrl] with a handoff token (`_bvh`) added, for a link the app opens in the
     * browser. Returns [forUrl] unchanged without analytics consent, when the edge refuses (the host is
     * not a property with handoff on) or does not answer, so a link always works.
     */
    fun handoffToken(forUrl: String): String {
        val uri = try { java.net.URI(forUrl) } catch (_: Exception) { return forUrl }
        val host = uri.host
        if (uri.scheme !in listOf("http", "https") || host == null) return forUrl
        val subject = synchronized(this) { if (status != Consent.GRANTED) return forUrl; subjectId }
        val origin = "${uri.scheme}://$host" + (if (uri.port >= 0) ":${uri.port}" else "")
        val token = try {
            postJson(Routes.HANDOFF_ISSUE, mapOf("subject" to subject, "audience" to origin))["token"] as? String
        } catch (_: Exception) { null } ?: return forUrl
        val q = (uri.rawQuery ?: "").split("&").filter { it.isNotEmpty() && !it.startsWith("_bvh=") }
        val query = (q + "_bvh=" + URLEncoder.encode(token, "UTF-8")).joinToString("&")
        return forUrl.substringBefore('#').substringBefore('?') + "?" + query +
            (uri.rawFragment?.let { "#$it" } ?: "")
    }

    /**
     * Redeems the token of a link that opened the app: `networkId`, `sameOrg`, and `sourcePropertyId` and
     * `subject` when `sameOrg`. Null when the link carries none, there is no consent, or the edge refuses.
     */
    fun redeemHandoff(url: String): Map<String, Any>? {
        val token = try {
            (java.net.URI(url).rawQuery ?: "").split("&").firstOrNull { it.startsWith("_bvh=") }
                ?.substringAfter("=")?.let { java.net.URLDecoder.decode(it, "UTF-8") }
        } catch (_: Exception) { null } ?: return null
        val subject = synchronized(this) { if (status != Consent.GRANTED) return null; subjectId }
        val j = try {
            postJson(Routes.HANDOFF_REDEEM, mapOf("token" to token, "subject" to subject))
        } catch (_: Exception) { return null }
        val nid = j["network_id"] as? String ?: return null
        val out = mutableMapOf<String, Any>("networkId" to nid, "sameOrg" to (j["same_org"] == true))
        (j["source_property_id"] as? String)?.let { out["sourcePropertyId"] = it }
        (j["subject"] as? String)?.let { out["subject"] = it }
        return out
    }

    private fun postJson(route: String, fields: Map<String, Any?>): Map<*, *> {
        val (code, body) = reader.send("$endpoint$route?k=$k", deepJson(fields.filterValues { it != null }), visitorHeaders())
        if (code !in 200..299) {
            throw BivrothaException.from(code, body)
        }
        return parseJson(body) as? Map<*, *> ?: emptyMap<String, Any?>()
    }

    private fun subjectPath() = URLEncoder.encode(subjectId, "UTF-8").replace("+", "%20")

    /**
     * The user's profile document (GET /v1/profiles/{subject}): only granted purposes, never
     * identifiers. Null without personalization consent.
     */
    fun profile(include: List<String> = emptyList(), keys: List<String> = emptyList(), explain: Boolean = false): Map<*, *>? {
        val path = synchronized(this) { if (!canPersonalize()) return null; subjectPath() }
        val enc = { v: String -> URLEncoder.encode(v, "UTF-8") }
        var q = "k=$k&purpose=personalization"
        if (include.isNotEmpty()) q += "&include=" + enc(include.joinToString(","))
        if (keys.isNotEmpty()) q += "&keys=" + enc(keys.joinToString(","))
        if (explain) q += "&explain=1"
        val (code, body) = reader.send("$endpoint/v1/profiles/$path?$q", null, visitorHeaders())
        if (code !in 200..299) throw BivrothaException(code)
        return parseJson(body) as? Map<*, *>
    }

    /**
     * The user's stated preferences. Only analytics consent (a stable id) is needed: a person can
     * always see what they told us. Null before consent.
     */
    fun preferences(): Map<*, *>? = prefs("GET", null)

    /** Sets preferences; a null value clears one key. */
    fun setPreferences(values: Map<String, Any?>): Map<*, *>? = prefs("PUT", deepJson(mapOf("values" to values)))

    /** Sets the `sizes` preference: the person's sizes per garment domain and sizing system. */
    fun setSizes(sizes: List<SizeEntry>): Map<*, *>? = setPreferences(mapOf("sizes" to sizes.map { it.toMap() }))

    /**
     * The user's saved searches (MK-43): standing queries that alert them to new and back-in-stock
     * items, oldest first. Empty before consent.
     */
    fun savedSearches(): List<Map<*, *>> =
        (prefs("GET", null, "standing-queries")?.get("queries") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()

    /** Saves a search (creates or replaces [id]): `catalog`, `query`, `filters`, `alerts` (instant, daily or never); a text or at least one filter. */
    fun saveSearch(id: String, search: Map<String, Any?>): Map<*, *>? =
        prefs("PUT", deepJson(search), "standing-queries/${searchId(id)}")

    /** Removes a saved search and the alerts it had not yet sent. */
    fun removeSearch(id: String): Map<*, *>? = prefs("DELETE", null, "standing-queries/${searchId(id)}")

    private fun searchId(id: String) = java.net.URLEncoder.encode(id, "UTF-8").replace("+", "%20")

    /** Clears every stated preference. */
    fun clearPreferences(): Map<*, *>? = prefs("DELETE", null)

    /**
     * Native in-app channel: unread journey messages, newest first. Sending already required the
     * journey's consent purpose, so reading needs only consent (a stable id). Empty before consent.
     */
    fun messages(limit: Int? = null): List<Map<*, *>> {
        val path = synchronized(this) { if (status != Consent.GRANTED) return emptyList(); subjectPath() }
        val lim = if (limit != null) "&limit=$limit" else ""
        val (code, body) = reader.send(
            endpoint + Routes.MESSAGES.replace("{subject}", path) + "?k=$k$lim", null, visitorHeaders())
        if (code !in 200..299) throw BivrothaException(code)
        return ((parseJson(body) as? Map<*, *>)?.get("messages") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
    }

    /** Marks messages read once shown or dismissed; returns how many changed. */
    fun markRead(ids: List<String>): Int {
        val path = synchronized(this) { if (status != Consent.GRANTED || ids.isEmpty()) return 0; subjectPath() }
        val (code, res) = requester.request(
            "POST", endpoint + Routes.MESSAGES.replace("{subject}", path) + "/read?k=$k",
            deepJson(mapOf("ids" to ids.take(100))), visitorHeaders())
        if (code !in 200..299) throw BivrothaException(code)
        return ((parseJson(res) as? Map<*, *>)?.get("read") as? Number)?.toInt() ?: 0
    }

    private fun prefs(method: String, body: String?, tail: String = "preferences"): Map<*, *>? {
        val path = synchronized(this) { if (status != Consent.GRANTED) return null; subjectPath() }
        val (code, res) = requester.request(
            method, "$endpoint/v1/profiles/$path/$tail?k=$k", body, visitorHeaders())
        if (code !in 200..299) throw BivrothaException(code)
        return parseJson(res) as? Map<*, *>
    }

    private fun post(events: List<String>): Int = send(events).status

    /**
     * Sends the batch in its wire form (EV-20): shared fields once in `defaults`, and one `sentAt`
     * stamped now, when the batch is sent, never when its events were queued. Lines of the disk queue
     * that do not parse (a torn write) are skipped, so they leave the queue with the batch.
     */
    private fun send(events: List<String>): TransportAnswer {
        @Suppress("UNCHECKED_CAST")
        val parsed = events.mapNotNull { runCatching { parseJson(it) as? Map<String, Any?> }.getOrNull() }
        if (parsed.isEmpty()) return TransportAnswer(200)
        val body = toWireBatch(parsed, Instant.ofEpochMilli(clock()).toString()).json()
        val url = "$endpoint${Routes.BATCH}?k=$k"
        if (visitorTokenProvider == null) return transport.send(url, body, appHeaders())
        // Write proof (EV-23): send the provider's token; on visitor_token_required / _invalid ask for a
        // new one and send the same batch once more.
        val first = transport.send(url, body, appHeaders() + providerHeader(renew = false))
        if (!visitorRefused(first)) return first
        return transport.send(url, body, appHeaders() + providerHeader(renew = true))
    }

    private var providedToken: String? = null

    /** The cached provider token until it expires (`v1.<expiry epoch seconds>.<sig>`), else a new one. */
    private fun providerHeader(renew: Boolean): Map<String, String> {
        val cached = providedToken
        val exp = cached?.split(".")?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
        val token = if (!renew && cached != null && exp * 1000 > clock()) cached
            else visitorTokenProvider?.invoke(anon).also { providedToken = it }
        return if (token == null) emptyMap() else mapOf("X-Bivrotha-Visitor" to token)
    }

    private fun visitorRefused(a: TransportAnswer): Boolean =
        (a.status == 401 || a.status == 403) &&
            BivrothaException.from(a.status, a.body, a.retryAfterHeader).code.let {
                it == "visitor_token_required" || it == "visitor_token_invalid"
            }

    /** The session id (EV-22): the host's own, else one kept across events and rolled after the timeout of inactivity. */
    private fun touchSession(): String {
        sessionId?.let { f -> runCatching { f() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it.take(128) } }
        val now = clock()
        val timeout = remoteSessionSeconds?.let { it * 1000L } ?: sessionTimeoutMs
        val cur = sid
        val id = if (cur == null || now - sidAt > timeout) {
            if (cur != null) campaign = null // a rolled session starts a new landing; the first one keeps the link that opened it
            uuidv7(now).also { sid = it }
        } else cur
        sidAt = now
        return id
    }

    /** The typed context of one event: locale, timezone, session id and what the host and the app tell. */
    private fun contextJson(): String {
        val c = LinkedHashMap<String, Any?>()
        c["locale"] = java.util.Locale.getDefault().toLanguageTag()
        c["timezone"] = java.util.TimeZone.getDefault().id
        c.putAll(host.contextFields())
        c["sessionId"] = touchSession()
        val screen = LinkedHashMap<String, Any?>((c["screen"] as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value })
        screenName?.let { screen["name"] = it.take(256) }
        if (screen.isNotEmpty()) c["screen"] = screen
        val net = runCatching { network?.invoke() }.getOrNull()
        if (net != null && net in NETWORK_TYPES) c["network"] = mapOf("type" to net)
        campaign?.let { c["campaign"] = it }
        return deepJson(c)
    }

    private fun load(): List<String> = if (queueFile.exists()) queueFile.readLines().filter { it.isNotBlank() } else emptyList()

    private fun save(q: List<String>) {
        dir.mkdirs()
        val tmp = File(dir, "bvr_q.tmp")
        tmp.writeText(q.joinToString("") { it + "\n" })
        tmp.renameTo(queueFile)
    }

    private fun make(name: String, raw: Map<String, Any?>, perEvent: String? = null): String {
        val g = groupId
        val grouped = g != null && name != "consent.revoke" && "\$group_id" !in raw
        val attrs = if (grouped) raw + mapOf("\$group_id" to g) else raw
        val tp = validTraceparent(perEvent)
            ?: validTraceparent(runCatching { traceparent?.invoke() }.getOrNull())
        val acct = accountId?.let { ""","accountId":${js(it)}""" } ?: ""
        // no schemaVersion: the edge takes the latest registered schema (EV-56 default, sdk/conformance.json mobile invariants)
        return """{"eventId":${js(uuidv7())},"eventName":${js(name)},""" +
            """"occurredAt":${js(Instant.now().toString())},"subject":{"propertyIdScoped":${js(anon)}$acct},""" +
            // the edge rejects events without a purpose; events only leave after analytics consent
            """"purposes":["PURPOSE_ANALYTICS"],""" +
            // context is a closed proto message on the edge: unknown keys reject the whole event
            """"context":${contextJson()},""" +
            """"attributes":${obj(attrs)},"provenance":{"sdk":"bivrotha-kotlin","sdkVersion":"$SDK_VERSION"}""" +
            // DX-107: the event's own value wins over the app's; an invalid one is not sent
            (tp?.let { ""","traceparent":${js(it)}""" } ?: "") + "}"
    }

    /**
     * The automatic wiring (EV-48). androidx.lifecycle is reached by reflection, so this module keeps
     * zero dependencies: when `ProcessLifecycleOwner` is present, install/update detection runs and an
     * [AppLifecycle] is registered on the process lifecycle (on the main thread). Without it (a plain
     * JVM, or an app that does not use lifecycle-process) nothing happens and [AppLifecycle] stays manual.
     */
    init {
        if (autoLifecycle) runCatching {
            val owner = Class.forName("androidx.lifecycle.ProcessLifecycleOwner")
            val observer = Class.forName("androidx.lifecycle.DefaultLifecycleObserver")
            trackInstallOrUpdate()
            val life = AppLifecycle(this)
            autoLife = life
            val proxy = java.lang.reflect.Proxy.newProxyInstance(observer.classLoader, arrayOf(observer)) { _, m, _ ->
                when (m.name) { "onStart" -> life.onForeground(); "onStop" -> life.onBackground() }
                null
            }
            val register = Runnable {
                runCatching {
                    val lifecycle = owner.getMethod("get").invoke(null).let { it.javaClass.getMethod("getLifecycle").invoke(it) }
                    lifecycle.javaClass.getMethod("addObserver", Class.forName("androidx.lifecycle.LifecycleObserver")).invoke(lifecycle, proxy)
                }
            }
            val looper = Class.forName("android.os.Looper").getMethod("getMainLooper").invoke(null)
            val handler = Class.forName("android.os.Handler").getConstructor(Class.forName("android.os.Looper")).newInstance(looper)
            handler.javaClass.getMethod("post", Runnable::class.java).invoke(handler, register)
        }
    }
}

private val NETWORK_TYPES = setOf("wifi", "cellular", "ethernet", "offline", "other")

private val rng = SecureRandom()

/** UUIDv7: the edge rejects any other event id version. */
fun uuidv7(now: Long = System.currentTimeMillis()): String {
    val b = ByteArray(16).also { rng.nextBytes(it) }
    var t = now
    for (i in 5 downTo 0) { b[i] = (t and 0xff).toByte(); t = t shr 8 }
    b[6] = ((b[6].toInt() and 0x0f) or 0x70).toByte()
    b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
    val h = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return "${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}"
}

private val CAMPAIGN = setOf("utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content")

/** utm_* attribution plus scheme://host/path from a deep link; everything else in the query is dropped. */
fun attribution(url: String): Map<String, Any?> {
    val m = Regex("""^([a-zA-Z][a-zA-Z0-9+.-]*://[^?#]*)(?:\?([^#]*))?""").find(url.trim()) ?: return emptyMap()
    val out = linkedMapOf<String, Any?>("link" to m.groupValues[1])
    for (pair in m.groupValues[2].split("&")) {
        val i = pair.indexOf('=')
        if (i <= 0) continue
        val (k, v) = try {
            java.net.URLDecoder.decode(pair.substring(0, i), "UTF-8").lowercase() to
                java.net.URLDecoder.decode(pair.substring(i + 1), "UTF-8")
        } catch (_: IllegalArgumentException) { continue } // malformed escape: skip the pair
        if (k in CAMPAIGN && v.isNotEmpty()) out[k] = v
    }
    return out
}

/** Local flag evaluation; mirrors engine/crates/experiment and the browser SDK bit for bit. */
object Flags {
    /** FNV-1a 64 over salt, flag and subject, each followed by 0xff; top 53 bits as [0, 1). */
    fun bucket(salt: String, flag: String, subject: String): Double {
        var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (p in listOf(salt, flag, subject)) {
            for (b in p.toByteArray(Charsets.UTF_8) + 0xff.toByte()) {
                h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
            }
        }
        return (h ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    /** v1 signature kept for callers: no traits, environment or clock. */
    fun evaluate(f: Flag, subject: String, segments: List<String> = emptyList()): Pair<String, Boolean> {
        val d = evaluate(f, FlagContext(subject, segments = segments))
        return d.variant to d.exposure
    }

    /** RFC 3339 to Unix ms; null when malformed (the bound is then ignored, like the engine). */
    internal fun parseMs(s: String?): Long? =
        if (s.isNullOrEmpty()) null
        else try {
            java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli()
        } catch (_: java.time.format.DateTimeParseException) {
            null
        }

    private fun same(a: Any?, b: Any?): Boolean =
        if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b

    /** One targeting condition; a missing attribute only satisfies the negative operators. */
    fun matches(c: Condition, ctx: FlagContext): Boolean {
        val actual: Any? = when {
            c.attr == "audience" -> ctx.segments
            c.attr == "environment" -> ctx.environment
            c.attr == "subject" -> ctx.subject
            c.attr.startsWith("trait.") -> ctx.traits[c.attr.substring(6)]
            else -> null
        }
        val list = c.value as? List<*> ?: listOf(c.value)
        fun anyIn(a: Any?) = (a as? List<*> ?: listOf(a)).any { x -> list.any { same(x, it) } }
        fun cmp(a: Any?): Int? = when {
            a is Number && c.value is Number -> a.toDouble().compareTo((c.value as Number).toDouble())
            a is String && c.value is String -> a.compareTo(c.value as String)
            else -> null
        }
        when (c.op) {
            "exists", "known" -> return actual != null
            "not_exists", "unknown" -> return actual == null
            "not_in", "neq" -> return actual == null || !anyIn(actual)
        }
        if (actual == null) return false
        return when (c.op) {
            "in", "eq" -> anyIn(actual)
            "gt" -> (cmp(actual) ?: return false) > 0
            "gte" -> (cmp(actual) ?: return false) >= 0
            "lt" -> (cmp(actual) ?: return false) < 0
            "lte" -> (cmp(actual) ?: return false) <= 0
            "contains" -> when (actual) {
                is String -> (c.value as? String)?.let { actual.contains(it) } ?: false
                is List<*> -> actual.any { same(it, c.value) }
                else -> false
            }
            else -> false
        }
    }

    /** Pure local evaluation of ruleset v2; mirrors the engine so server and SDK agree. */
    fun evaluate(f: Flag, ctx: FlagContext): FlagDecision {
        fun decide(k: String, exposure: Boolean) =
            FlagDecision(k, f.variants.firstOrNull { it.key == k }?.value ?: k, exposure)
        val def = decide(f.defaultVariant, false)
        val total = f.variants.sumOf { it.weight }
        if (!ctx.personalization || !f.enabled || total == 0.0 || ctx.subject.isEmpty()) return def
        if (f.environments.isNotEmpty() && ctx.environment !in f.environments) return def
        if (ctx.now != null) {
            val start = parseMs(f.startAt)
            val end = parseMs(f.endAt)
            if ((start != null && ctx.now < start) || (end != null && ctx.now >= end)) return def
        }
        fun split(pct: Double): FlagDecision {
            if (bucket("rollout", f.key, ctx.subject) * 100 >= pct.coerceIn(0.0, 100.0)) return def
            var at = bucket("variant", f.key, ctx.subject) * total
            for (v in f.variants) {
                if (at < v.weight) return decide(v.key, true)
                at -= v.weight
            }
            return def
        }
        for (r in f.rules) {
            if (r.conditions.all { matches(it, ctx) }) {
                return if (r.variant != null) decide(r.variant, false) else split(r.rolloutPct ?: 100.0)
            }
        }
        if (!f.audience.isNullOrEmpty() && f.audience !in ctx.segments) return def
        return split(f.rolloutPct ?: 100.0)
    }

    /** 'affinity:*' style glob: '*' matches any run of characters. */
    fun globMatch(pattern: String, s: String): Boolean =
        Regex(pattern.split("*").joinToString(".*") { Regex.escape(it) }).matches(s)
}

internal fun parseFlags(body: String): Map<String, Flag> = parseFlagDoc(body).second

/** The flag document: (environment, flags by key). */
internal fun parseFlagDoc(body: String): Pair<String?, Map<String, Flag>> {
    val doc = parseJson(body) as? Map<*, *>
    return doc?.get("environment") as? String to parseFlagList(doc?.get("flags"))
}

internal fun parseFlagList(raw: Any?): Map<String, Flag> =
    (raw as? List<*>).orEmpty().mapNotNull { x ->
        val m = x as? Map<*, *> ?: return@mapNotNull null
        Flag(
            key = m["key"] as? String ?: return@mapNotNull null,
            enabled = m["enabled"] == true,
            defaultVariant = m["default_variant"] as? String ?: "control",
            variants = (m["variants"] as? List<*>).orEmpty().mapNotNull { v ->
                val vm = v as? Map<*, *> ?: return@mapNotNull null
                Variant(
                    vm["key"] as? String ?: return@mapNotNull null,
                    (vm["weight"] as? Double) ?: 0.0,
                    vm["value"],
                )
            },
            audience = m["audience"] as? String,
            rolloutPct = m["rollout_pct"] as? Double,
            type = m["type"] as? String ?: "string",
            rules = (m["rules"] as? List<*>).orEmpty().mapNotNull { r ->
                val rm = r as? Map<*, *> ?: return@mapNotNull null
                Rule(
                    conditions = (rm["conditions"] as? List<*>).orEmpty().mapNotNull { c ->
                        val cm = c as? Map<*, *> ?: return@mapNotNull null
                        Condition(cm["attr"] as? String ?: "", cm["op"] as? String ?: "", cm["value"])
                    },
                    variant = rm["variant"] as? String,
                    rolloutPct = rm["rollout_pct"] as? Double,
                    id = rm["id"] as? String,
                )
            },
            environments = (m["environments"] as? List<*>).orEmpty().filterIsInstance<String>(),
            startAt = m["start_at"] as? String,
            endAt = m["end_at"] as? String,
            epoch = (m["epoch"] as? Double)?.toLong() ?: 0L,
        )
    }.associateBy { it.key }

/** Minimal JSON reader (the JDK has none): objects, arrays, strings, numbers as Double, booleans, null. */
internal fun parseJson(src: String): Any? {
    var i = 0
    fun ws() { while (i < src.length && src[i].isWhitespace()) i++ }
    fun str(): String {
        val sb = StringBuilder(); i++
        while (src[i] != '"') {
            if (src[i] == '\\') {
                i++
                when (val ch = src[i]) {
                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                    'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                    'u' -> { sb.append(src.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                    else -> sb.append(ch)
                }
            } else sb.append(src[i])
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
            else -> { val j = i; while (i < src.length && src[i] !in ",}] \n\r\t") i++
                when (val t = src.substring(j, i)) { "true" -> true; "false" -> false; "null" -> null; else -> t.toDouble() } }
        }
    }
    return value()
}

private fun obj(m: Map<String, Any?>) = m.entries.joinToString(",", "{", "}") { "${js(it.key)}:${value(it.value)}" }

private fun value(v: Any?): String = when (v) {
    null -> "null"
    is Boolean -> v.toString()
    is Number -> if (v.toDouble().isFinite()) v.toString() else "null"
    else -> js(v.toString())
}

private fun js(s: String): String = buildString {
    append('"')
    for (c in s) when {
        c == '"' -> append("\\\"")
        c == '\\' -> append("\\\\")
        c < ' ' -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
    append('"')
}
