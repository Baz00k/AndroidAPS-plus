package app.aaps.plus.closedloop.sim.artifact

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SimFormatTest {

    @Test
    fun fixedFormatsDecimalsUsesHalfEvenAndNormalizesNegativeZero() {
        assertEquals("0", SimFormat.fixed(-0.0, 0))
        assertEquals("0.0", SimFormat.fmt1(-0.04))
        assertEquals("0.00", SimFormat.fmt2(-0.004))
        assertEquals("0.000", SimFormat.fmt3(-0.0004))
        assertEquals("-0.01", SimFormat.fmt2(-0.006))
        assertEquals("12.35", SimFormat.fmt2(12.346))
        assertEquals("0.2", SimFormat.fmt1(0.25))
        assertEquals("1.00", SimFormat.fmt2(1.005))
        assertEquals("0.005", SimFormat.fmt3(0.005))
    }

    @Test
    fun fixedHandlesNonFiniteAndBoundaryValuesWithoutOverflow() {
        assertEquals("NaN", SimFormat.fmt3(Double.NaN))
        assertEquals("Inf", SimFormat.fmt3(Double.POSITIVE_INFINITY))
        assertEquals("-Inf", SimFormat.fmt3(Double.NEGATIVE_INFINITY))

        val huge = 1e20
        assertEquals(huge.toString(), SimFormat.fmt3(huge))
        assertEquals((-huge).toString(), SimFormat.fmt3(-huge))

        val posPow63 = 9.223372036854776E18
        val negPow63 = -9.223372036854776E18
        assertEquals(posPow63.toString(), SimFormat.fixed(posPow63, 0))
        assertEquals(negPow63.toString(), SimFormat.fixed(negPow63, 0))

        val negScaledBoundary = -9.223372036854776E16
        assertEquals(negScaledBoundary.toString(), SimFormat.fmt2(negScaledBoundary))
        assertEquals((-9.223372036854776E15).toString(), SimFormat.fmt3(-9.223372036854776E15))
    }

    @Test
    fun signedAddsPlusOnlyForPositiveFiniteNonZero() {
        assertEquals("+0.250", SimFormat.signed(0.25, 3))
        assertEquals("-0.800", SimFormat.signed(-0.8, 3))
        assertEquals("0.0", SimFormat.signed(0.0, 1))
        assertEquals("0.000", SimFormat.signed(0.0, 3))
        assertEquals("0.000", SimFormat.signed(-0.0001, 3))
        assertEquals("NaN", SimFormat.signed(Double.NaN, 3))
        assertEquals("Inf", SimFormat.signed(Double.POSITIVE_INFINITY, 3))
    }

    @Test
    fun tableCellEscapesPipesAndFlattensLineBreaks() {
        assertEquals("a\\|b c d", SimFormat.tableCell("a|b\nc\r\nd"))
    }

    @Test
    fun dateTimeMinutesFormatsUtcAndPreservesMinutesForWideYears() {
        assertEquals("2024-06-15 00:05", SimFormat.dateTimeMinutes(1_718_409_900_000L, TimeZone.UTC))
        // 10000-01-01 12:34 UTC (5-digit year must not truncate minute digits).
        val year10000Ms = 253_402_346_040_000L
        assertEquals("10000-01-01 12:34", SimFormat.dateTimeMinutes(year10000Ms, TimeZone.UTC))
    }

    @Test
    fun fixedRejectsOutOfRangeDecimals() {
        assertFailsWith<IllegalArgumentException> { SimFormat.fixed(1.0, -1) }
        assertFailsWith<IllegalArgumentException> { SimFormat.fixed(1.0, 7) }
    }
}
