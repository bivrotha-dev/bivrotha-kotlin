package net.bivrotha

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MoneyTest {
    @Test
    fun roundsToTheMinorUnit() {
        assertEquals(Money("12.30", "EUR"), Money.of(12.3, "eur"))
        assertEquals("1500", Money.of(1500.0, "JPY").amount)
        val kwd = mapOf("amount" to "-1.500", "currency" to "KWD")
        assertEquals(kwd, Money.of(-1.5, "kwd").toMap())
    }

    @Test
    fun rejects() {
        assertFailsWith<IllegalArgumentException> { Money.of("ten", "USD") }
        assertFailsWith<IllegalArgumentException> { Money.of(1.0, "dollars") }
        assertFailsWith<IllegalArgumentException> { Money.of(Double.NaN, "USD") }
    }
}
