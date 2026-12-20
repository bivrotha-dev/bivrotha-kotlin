package net.bivrotha

import java.math.BigDecimal

/**
 * A value in a unit that is not an ISO 4217 currency (EV-54): points, credits, tokens. The amount is
 * a decimal string the edge rounds half to even to the decimals the org registered for the unit
 * (`PUT /events/units`, warning `money_rounded`); an unregistered code is kept and warned
 * `units:unregistered`. A unit is never converted to a currency.
 * `bv.track("purchase", mapOf("order_id" to "o1", "gmv" to Units.of(12.1234567, "usdc").toMap()))`
 */
data class Units(val amount: String, val unit: String) {
    /** The attribute value to send. */
    fun toMap(): Map<String, String> = mapOf("amount" to amount, "unit" to unit)

    companion object {
        private val DECIMAL = Regex("""^-?[0-9]+(\.[0-9]+)?$""")
        private val CODE = Regex("^[A-Z][A-Z0-9_]{1,11}$")

        private fun code(u: String): String = u.trim().uppercase().also {
            require(CODE.matches(it)) { "units: \"$u\" is not a unit code" }
        }

        /** A number is written as its shortest decimal string, never in exponent form. */
        fun of(amount: Double, unit: String): Units {
            val u = code(unit)
            require(amount.isFinite()) { "units: $amount is not a decimal amount" }
            val s = BigDecimal(amount.toString()).stripTrailingZeros().toPlainString()
            return Units(if (s == "-0") "0" else s, u)
        }

        fun of(amount: Long, unit: String): Units = Units(amount.toString(), code(unit))

        /** A string is kept as written; it must be a decimal ("12.1234567"). */
        fun of(amount: String, unit: String): Units {
            val a = amount.trim()
            require(DECIMAL.matches(a)) { "units: \"$amount\" is not a decimal amount" }
            return Units(a, code(unit))
        }
    }
}
