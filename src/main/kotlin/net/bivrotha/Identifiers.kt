package net.bivrotha

import java.security.MessageDigest

/** Identifier helpers (shared vectors: sdk/conformance.d/dx-sdk-helpers.json, run by every SDK). */
object Identifiers {
    private val emailInText = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    // A key is secret by its whole segments (camelCase, _, -, .), never by a substring: max_tokens, token_count,
    // tokenizer and passwordless_enabled are not.
    private val words = setOf("password", "passwd", "pwd", "passphrase", "secret", "ssn", "cvv", "cvc", "authorization")
    private val joined = setOf("apikey", "accesskey", "privatekey", "secretkey", "cardnumber", "cardnum", "accesstoken", "refreshtoken", "idtoken", "authtoken", "apitoken", "bearertoken", "sessiontoken", "csrftoken")
    private val camel = Regex("([a-z0-9])([A-Z])")

    private fun secretKey(key: String): Boolean {
        val seg = camel.replace(key, "$1 $2").split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }.map { it.lowercase() }
        return seg == listOf("token") || seg.withIndex().any { (i, w) -> w in words || w in joined || (i > 0 && (seg[i - 1] + w) in joined) }
    }

    /** Trimmed, lower-cased address; for gmail.com and googlemail.com also without dots and +tag. null when it is not an address. */
    fun normalizeEmail(raw: String): String? {
        val s = raw.trim().lowercase()
        val at = s.indexOf('@')
        if (at < 1 || at != s.lastIndexOf('@') || s.any { it.isWhitespace() }) return null
        var local = s.substring(0, at)
        var domain = s.substring(at + 1)
        if ('.' !in domain || domain.startsWith(".") || domain.endsWith(".")) return null
        if (domain == "gmail.com" || domain == "googlemail.com") {
            local = local.substringBefore('+').replace(".", "")
            domain = "gmail.com"
            if (local.isEmpty()) return null
        }
        return "$local@$domain"
    }

    /** E.164 (+14155552671) or null. A number without + or 00 needs [defaultCallingCode] (digits, e.g. "44"); its one leading 0 is dropped, except for code 1. */
    fun normalizePhone(raw: String, defaultCallingCode: String? = null): String? {
        val s = raw.trim()
        if (!Regex("^\\+?[0-9\\s().-]*$").matches(s)) return null
        var digits = s.filter { it in '0'..'9' }
        when {
            s.startsWith("+") -> {}
            digits.startsWith("00") -> digits = digits.substring(2)
            defaultCallingCode != null && Regex("^[0-9]{1,3}$").matches(defaultCallingCode) ->
                digits = defaultCallingCode + (if (defaultCallingCode == "1") digits else digits.removePrefix("0"))
            else -> return null
        }
        return if (Regex("^[1-9][0-9]{7,14}$").matches(digits)) "+$digits" else null
    }

    /** SHA-256 (lower-case hex) of the normalized email or phone ("email" or "phone"), the form ad platforms match on; null when it does not normalize. */
    fun hashIdentifier(kind: String, raw: String, defaultCallingCode: String? = null): String? {
        require(kind == "email" || kind == "phone") { "kind is email or phone" }
        val v = (if (kind == "email") normalizeEmail(raw) else normalizePhone(raw, defaultCallingCode)) ?: return null
        return MessageDigest.getInstance("SHA-256").digest(v.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /**
     * A copy (maps, lists and strings) with secret keys set to "[redacted]" and email addresses in text to "[email]".
     * [allow] and [deny] are key names (any case, exact) that are never or always redacted; deny wins.
     */
    fun scrubPii(value: Any?, allow: List<String> = emptyList(), deny: List<String> = emptyList()): Any? {
        val a = allow.map { it.lowercase() }.toSet()
        val d = deny.map { it.lowercase() }.toSet()
        fun walk(v: Any?): Any? = when (v) {
            is String -> emailInText.replace(v, "[email]")
            is List<*> -> v.map { walk(it) }
            is Map<*, *> -> v.entries.associate { (k, x) ->
                val l = k.toString().lowercase()
                k to (if (l in d || (l !in a && secretKey(k.toString()))) "[redacted]" else walk(x))
            }
            else -> v
        }
        return walk(value)
    }
}
