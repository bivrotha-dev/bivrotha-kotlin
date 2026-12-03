package net.bivrotha

import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID

enum class Consent { GRANTED, DENIED, UNKNOWN }

/** POSTs a JSON body to url and returns the HTTP status; throws when offline. */
fun interface Transport { fun post(url: String, body: String): Int }

private val http by lazy { HttpClient.newHttpClient() }

val defaultTransport = Transport { url, body ->
    http.send(
        HttpRequest.newBuilder(URI(url)).header("content-type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
        HttpResponse.BodyHandlers.discarding(),
    ).statusCode()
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
    endpoint: String = "https://edge.bivrotha.net",
    private val batchSize: Int = 20,
    private val maxQueue: Int = 500,
    private val transport: Transport = defaultTransport,
) {
    private val endpoint = endpoint.trimEnd('/')
    private val queueFile get() = File(dir, "bvr_q.jsonl")
    private val idFile get() = File(dir, "bvr_aid")
    private var status = Consent.UNKNOWN
    private val mem = ArrayList<String>()
    private var anon = UUID.randomUUID().toString()
    private var accountId: String? = null

    val consent: Consent @Synchronized get() = status

    @Synchronized
    fun setConsent(s: Consent) {
        val was = status
        status = s
        if (s == Consent.GRANTED && was != Consent.GRANTED) {
            dir.mkdirs()
            if (idFile.exists()) anon = idFile.readText() else idFile.writeText(anon)
            save(load() + mem)
            mem.clear()
            flush()
        } else if (s != Consent.GRANTED && was == Consent.GRANTED) {
            mem.clear()
            queueFile.delete()
            idFile.delete()
            // revoke notice carries no profile data and is never stored
            runCatching { post(listOf(make("consent.revoke", emptyMap()))) }
        }
        if (s == Consent.DENIED) mem.clear()
    }

    @Synchronized
    fun track(name: String, attrs: Map<String, Any?> = emptyMap()) {
        val e = make(name, attrs)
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
    fun identify(id: String) { accountId = id; track("identify") }

    @Synchronized
    fun reset() {
        accountId = null; anon = UUID.randomUUID().toString(); mem.clear(); queueFile.delete()
        if (status == Consent.GRANTED) idFile.writeText(anon)
    }

    /** At-least-once: a batch leaves the disk queue only after a 2xx or a permanent 4xx. */
    @Synchronized
    fun flush() {
        if (status != Consent.GRANTED) return
        while (true) {
            val q = load()
            if (q.isEmpty()) return
            val batch = q.take(batchSize)
            val code = try { post(batch) } catch (_: Exception) { return }
            val permanent = code in 400..499 && code != 408 && code != 429
            if (code !in 200..299 && !permanent) return
            save(load().drop(batch.size))
        }
    }

    private fun post(events: List<String>): Int {
        val k = URLEncoder.encode(propertyKey, "UTF-8")
        return transport.post("$endpoint/v1/batch?k=$k", """{"events":[${events.joinToString(",")}]}""")
    }

    private fun load(): List<String> = if (queueFile.exists()) queueFile.readLines().filter { it.isNotBlank() } else emptyList()

    private fun save(q: List<String>) {
        dir.mkdirs()
        val tmp = File(dir, "bvr_q.tmp")
        tmp.writeText(q.joinToString("") { it + "\n" })
        tmp.renameTo(queueFile)
    }

    private fun make(name: String, attrs: Map<String, Any?>): String {
        val acct = accountId?.let { ""","accountId":${js(it)}""" } ?: ""
        return """{"eventId":${js(UUID.randomUUID().toString())},"eventName":${js(name)},"schemaVersion":1,""" +
            """"occurredAt":${js(Instant.now().toString())},"subject":{"propertyIdScoped":${js(anon)}$acct},""" +
            """"context":{"locale":${js(java.util.Locale.getDefault().toLanguageTag())}},""" +
            """"attributes":${obj(attrs)},"provenance":{"sdk":"bivrotha-kotlin","sdkVersion":"0.1.0"}}"""
    }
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
