package net.bivrotha

import java.security.MessageDigest

// ---- deterministic event ids (EV-18) ----

private val DNS_NAMESPACE = "6ba7b8109dad11d180b400c04fd430c8".chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/** RFC 4122 name-based UUID, version 5: SHA-1 of the namespace bytes followed by the name. */
private fun uuid5(namespace: ByteArray, name: String): ByteArray {
    val md = MessageDigest.getInstance("SHA-1")
    md.update(namespace)
    md.update(name.toByteArray(Charsets.UTF_8))
    val id = md.digest().copyOf(16)
    id[6] = ((id[6].toInt() and 0x0f) or 0x50).toByte()
    id[8] = ((id[8].toInt() and 0x3f) or 0x80).toByte()
    return id
}

/**
 * A deterministic event id: a UUIDv5 whose namespace is UUIDv5(DNS namespace, [namespace]) and whose
 * name is [parts] joined with U+001F, as UTF-8. Use the ids of the fact itself as the parts
 * (`eventIdFrom("orders", "shop-1", "o-1")`), so every system that reports the fact derives the same
 * id and a repeat is answered `duplicate`. Parts must not contain U+001F.
 */
fun eventIdFrom(namespace: String, vararg parts: String): String {
    require(namespace.isNotEmpty()) { "eventIdFrom: namespace must be a non-empty string" }
    val h = uuid5(uuid5(DNS_NAMESPACE, namespace), parts.joinToString("\u001f"))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return "${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}"
}

// ---- W3C trace context (DX-107) ----

private val TRACEPARENT = Regex("^[0-9a-f]{2}-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}$")

/** The traceparent when it is valid W3C trace context (lowercase hex, version not ff, ids not all zero), else null. */
fun validTraceparent(v: String?): String? {
    val m = v?.let { TRACEPARENT.find(it) } ?: return null
    if (v.startsWith("ff-") || m.groupValues[1].all { it == '0' } || m.groupValues[2].all { it == '0' }) return null
    return v
}

// ---- batch-level defaults (EV-20) ----

/** Fields merged one level deep: a sub-key moves to `defaults` when present and equal in every event. */
private val MERGED = listOf("context", "subject", "provenance")

/** Fields moved whole, when present and equal in every event. */
private val WHOLE = listOf("purposes", "consentRef")

/** The body of one POST /v1/batch: [events] without the hoisted fields, and the shared [defaults]. */
class WireBatch(val events: List<Map<String, Any?>>, val defaults: Map<String, Any?>) {
    fun json(): String = wireJson(mapOf("events" to events, "defaults" to defaults))
}

@Suppress("UNCHECKED_CAST")
private fun asMap(v: Any?): Map<Any?, Any?>? = v as? Map<Any?, Any?>

/**
 * The batch body: [defaults] holds the fields identical across the whole batch (a single event
 * hoists nothing) plus one `sentAt`, the client clock at send time; the events drop the hoisted
 * fields. The edge fills each event's gaps from `defaults`, so the batch means the same as the long
 * form, which stays valid: events queued on disk by an older SDK are unchanged.
 */
fun toWireBatch(batch: List<Map<String, Any?>>, sentAt: String): WireBatch {
    val events = batch.map { LinkedHashMap(it) }
    val defaults = LinkedHashMap<String, Any?>()
    defaults["sentAt"] = sentAt
    if (events.size < 2) return WireBatch(events, defaults)
    for (key in WHOLE) {
        val first = events[0][key] ?: continue
        if (events.all { it[key] == first }) {
            defaults[key] = first
            events.forEach { it.remove(key) }
        }
    }
    for (key in MERGED) {
        val first = asMap(events[0][key]) ?: continue
        val parts = events.map { asMap(it[key]) ?: return@map null }
        if (parts.any { it == null }) continue
        val shared = LinkedHashMap<String, Any?>()
        for ((sub, v) in first) {
            if (parts.all { p -> p!!.containsKey(sub) && p[sub] == v }) shared[sub.toString()] = v
        }
        if (shared.isEmpty()) continue
        defaults[key] = shared
        for ((i, e) in events.withIndex()) {
            val rest = parts[i]!!.filterKeys { k -> k.toString() !in shared }
            if (rest.isEmpty()) e.remove(key) else e[key] = rest
        }
    }
    return WireBatch(events, defaults)
}

/** JSON for parsed events: whole numbers print without the ".0" the reader's Double would add. */
internal fun wireJson(v: Any?): String = when (v) {
    is Map<*, *> -> v.entries.joinToString(",", "{", "}") { "${wireStr(it.key.toString())}:${wireJson(it.value)}" }
    is Iterable<*> -> v.joinToString(",", "[", "]") { wireJson(it) }
    is Double -> if (!v.isFinite()) "null" else if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    is Number, is Boolean -> v.toString()
    null -> "null"
    else -> wireStr(v.toString())
}

private fun wireStr(s: String): String = buildString {
    append('"')
    for (c in s) when {
        c == '"' -> append("\\\"")
        c == '\\' -> append("\\\\")
        c < ' ' -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
    append('"')
}
