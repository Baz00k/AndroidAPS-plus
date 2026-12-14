package app.aaps.pump.ypsopump.protocol

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class YpsoAmountsTest {

    @Test
    fun `amounts a float error below a step round up to it`() {
        assertThat(1.15 * 100).isLessThan(115.0)
        assertThat(YpsoAmounts.bolusCentiUnits(0.1 + 0.2).ok()).isEqualTo(30)
        assertThat(YpsoAmounts.bolusCentiUnits(1.2 - 1e-12).ok()).isEqualTo(120)
        assertThat(YpsoAmounts.bolusCentiUnits(0.7).ok()).isEqualTo(70)
        assertThat(YpsoAmounts.bolusCentiUnits(2.3).ok()).isEqualTo(230)
        assertThat(YpsoAmounts.bolusCentiUnits(4.35 - 0.05).ok()).isEqualTo(430)
    }

    @Test
    fun `amounts a float error above a step round down to it`() {
        assertThat(YpsoAmounts.bolusCentiUnits(1.2 + 1e-12).ok()).isEqualTo(120)
        assertThat(YpsoAmounts.bolusCentiUnits(0.30000000000000004).ok()).isEqualTo(30)
    }

    @Test
    fun `amounts between steps go to the nearest and a tie to the lower`() {
        assertThat(YpsoAmounts.bolusCentiUnits(1.16).ok()).isEqualTo(120)
        assertThat(YpsoAmounts.bolusCentiUnits(1.14).ok()).isEqualTo(110)
        assertThat(YpsoAmounts.bolusCentiUnits(1.15).ok()).isEqualTo(110)
        assertThat(YpsoAmounts.bolusCentiUnits(0.04).ok()).isEqualTo(0)
    }

    @Test
    fun `values that are not an amount are refused`() {
        listOf(-0.1, Double.NaN, Double.POSITIVE_INFINITY, 1e12).forEach {
            assertThat(YpsoAmounts.bolusCentiUnits(it)).isInstanceOf(YpsoEncoding.Refused::class.java)
        }
    }
}
