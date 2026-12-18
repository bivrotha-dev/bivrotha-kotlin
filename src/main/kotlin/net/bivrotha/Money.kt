package net.bivrotha

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * The money type (EV-12) for `revenue` and prices: a decimal string amount and an ISO 4217
 * currency. Negative amounts are refunds.
 * `bv.track("purchase", mapOf("order_id" to "o1", "revenue" to Money.of(12.3, "eur").toMap()))`
 */
data class Money(val amount: String, val currency: String) {
    /** The attribute value to send. */
    fun toMap(): Map<String, String> = mapOf("amount" to amount, "currency" to currency)

    companion object {
        private val ZERO =
            "BIF CLP DJF GNF JPY KMF KRW MGA PYG RWF UGX VND VUV XAF XOF XPF".split(" ").toSet()
        private val THREE = setOf("BHD", "JOD", "KWD", "OMR", "TND")
        private val DECIMAL = Regex("""^-?[0-9]+(\.[0-9]+)?$""")

        private fun code(c: String): String = c.trim().uppercase().also {
            require(Regex("^[A-Z]{3}$").matches(it)) { "money: \"$c\" is not an ISO 4217 code" }
        }

        /** A number is rounded to the currency's minor unit. */
        fun of(amount: Double, currency: String): Money {
            val c = code(currency)
            require(amount.isFinite()) { "money: $amount is not a decimal amount" }
            val digits = if (c in ZERO) 0 else if (c in THREE) 3 else 2
            val a = BigDecimal(amount.toString()).setScale(digits, RoundingMode.HALF_EVEN)
            return Money(a.toPlainString(), c)
        }

        /** A string must already be a decimal ("12.30"). */
        fun of(amount: String, currency: String): Money {
            val a = amount.trim()
            require(DECIMAL.matches(a)) { "money: \"$amount\" is not a decimal amount" }
            return Money(a, code(currency))
        }
    }
}
