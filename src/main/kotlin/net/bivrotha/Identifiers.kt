package net.bivrotha

import java.security.MessageDigest

/** Identifier helpers (shared vectors: sdk/conformance.d/dx-sdk-helpers.json, run by every SDK). */
object Identifiers {
    private val emailInText = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val sensitive = listOf("password", "passwd", "secret", "token", "ssn", "cvv", "cvc", "cardnumber", "authorization", "apikey")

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

    /** A copy (maps, lists and strings) with sensitive keys set to "[redacted]" and email addresses in text to "[email]". */
    fun scrubPii(value: Any?): Any? = when (value) {
        is String -> emailInText.replace(value, "[email]")
        is List<*> -> value.map { scrubPii(it) }
        is Map<*, *> -> value.entries.associate { (k, v) ->
            val key = k.toString().lowercase().replace("_", "").replace("-", "")
            k to (if (sensitive.any { it in key }) "[redacted]" else scrubPii(v))
        }
        else -> value
    }
}
