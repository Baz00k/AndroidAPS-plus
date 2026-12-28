package app.aaps.plus.closedloop.sim.shadow

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.math.exp
import kotlin.random.Random

class PercentileSketchTest {

    private fun sketch(values: List<Double>) = PercentileSketch().also { values.forEach(it::add) }

    @Test
    fun `percentiles are nearest-rank`() {
        val sketch = sketch((1..20).map { it.toDouble() }.shuffled(Random(1)))
        assertThat(sketch.percentile(50)).isWithin(0.01).of(10.0)
        assertThat(sketch.percentile(95)).isWithin(0.02).of(19.0)
        assertThat(sketch.percentile(100)).isEqualTo(20.0)
        assertThat(sketch.max).isEqualTo(20.0)
    }

    @Test
    fun `wide ranges stay within the promised error`() {
        val random = Random(7)
        val values = List(50_000) { exp(random.nextDouble(-6.0, 12.0)) }
        val sorted = values.sorted()
        val sketch = sketch(values)
        for (percent in listOf(1, 50, 95, 99)) {
            val exact = sorted[values.size * percent / 100 - 1]
            assertThat(sketch.percentile(percent)).isWithin(exact * 0.00101).of(exact)
        }
    }

    @Test
    fun `zeros, a single value and nothing at all`() {
        assertThat(sketch(List(19) { 0.0 } + 5.0).percentile(95)).isEqualTo(0.0)
        assertThat(sketch(listOf(3.0)).percentile(50)).isWithin(0.0031).of(3.0)
        assertThat(sketch(emptyList()).percentile(50)).isNull()
        assertThat(sketch(emptyList()).max).isNull()
        assertThrows<IllegalArgumentException> { sketch(listOf(Double.NaN)) }
        assertThrows<IllegalArgumentException> { sketch(listOf(-1.0)) }
    }
}
