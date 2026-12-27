package app.aaps.pump.ypsopump.protocol

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test

class YpsoAmountsTest {

    @Test
    fun `an amount goes to the nearest step and a tie to the lower, also a float error away from them`() {
        assertThat(1.15 * 100).isLessThan(115.0)
        val steps = mapOf(
            1.16 to 120, 1.14 to 110, 0.04 to 0,
            0.1549 to 20, 0.1501 to 20, 0.151 to 20, 0.154 to 20, 0.1549999 to 20, 0.1449 to 10, 0.1499 to 10, 0.11 to 10,
            0.1 + 0.2 to 30, 1.2 - 1e-12 to 120, 1.2 + 1e-12 to 120, 0.7 to 70, 2.3 to 230, 4.35 - 0.05 to 430,
            0.15 to 10, 1.15 to 110, 1.25 to 120, 1.25 + 1e-12 to 120, 1.25 - 1e-12 to 120
        )
        for ((units, centiUnits) in steps) assertWithMessage("$units U").that(YpsoAmounts.bolusCentiUnits(units).ok()).isEqualTo(centiUnits)
    }

    @Test
    fun `values that are not an amount are refused`() {
        listOf(-0.1, Double.NaN, Double.POSITIVE_INFINITY, 1e12).forEach {
            assertThat(YpsoAmounts.bolusCentiUnits(it)).isInstanceOf(YpsoEncoding.Refused::class.java)
        }
    }

    @Test
    fun `amounts whose step does not fit the wire are refused`() {
        assertThat(YpsoAmounts.bolusCentiUnits(21474836.47)).isInstanceOf(YpsoEncoding.Refused::class.java)
        assertThat(YpsoAmounts.bolusCentiUnits(21474836.5)).isInstanceOf(YpsoEncoding.Refused::class.java)
        assertThat(YpsoAmounts.bolusCentiUnits(Double.MAX_VALUE)).isInstanceOf(YpsoEncoding.Refused::class.java)
        assertThat(YpsoAmounts.bolusCentiUnits(21474836.4).ok()).isEqualTo(2147483640)
    }
}
