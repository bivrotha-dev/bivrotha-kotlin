package net.bivrotha

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** EV-54: the vectors of sdk/conformance.d/f-p21.json `unitsHelper`, which every SDK's units() reproduces. */
class UnitsTest {
    @Test
    fun numbersAreWrittenAsShortestDecimals() {
        assertEquals(Units("12.5", "USDC"), Units.of(12.5, "usdc"))
        assertEquals("0.0000001", Units.of(1e-7, "PTS").amount)
        assertEquals("12", Units.of(12.0, "pts").amount)
        assertEquals("-3", Units.of(-3L, "pts").amount)
        assertEquals("150000000000000000000", Units.of(1.5e20, "pts").amount)
    }

    @Test
    fun stringsAreKeptAsWritten() {
        assertEquals("12.1234567", Units.of("12.1234567", "usdc").amount)
        assertEquals("-3", Units.of("-3", "pts").amount)
        assertEquals("GOLD_2", Units.of("1", "gold_2").unit)
        assertEquals(mapOf("amount" to "1", "unit" to "PTS"), Units.of("1", "pts").toMap())
    }

    @Test
    fun rejects() {
        assertFailsWith<IllegalArgumentException> { Units.of("1", "1abc") }
        assertFailsWith<IllegalArgumentException> { Units.of("1", "x") }
        assertFailsWith<IllegalArgumentException> { Units.of("1", "ABCDEFGHIJKLM") }
        assertFailsWith<IllegalArgumentException> { Units.of("ten", "PTS") }
        assertFailsWith<IllegalArgumentException> { Units.of(Double.NaN, "PTS") }
    }
}
