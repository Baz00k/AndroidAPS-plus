package app.aaps.plus.calculator

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

internal class TypingRuleTest {

    private fun TypingRule.type(keys: String, into: String = ""): String = keys.fold(into) { text, key -> accept(text, text + key) }

    @Test
    fun `a refused point never joins the digits around it`() {
        val carbs = TypingRule(TypedField.CARBS, decimals = 0)

        assertThat(carbs.type("1.5")).isEqualTo("1")
        assertThat(carbs.accept("1", "")).isEmpty()
        assertThat(carbs.type("60")).isEqualTo("60")
        assertThat(TypingRule(TypedField.GLUCOSE, decimals = 0).type("8,6")).isEqualTo("8")
    }

    @Test
    fun `pasted text that is not a number is refused whole`() {
        val carbs = TypingRule(TypedField.CARBS, decimals = 0)

        assertThat(carbs.accept("", "1.5")).isEmpty()
        assertThat(carbs.accept("20", "60 g")).isEqualTo("20")
        assertThat(carbs.accept("20", "75")).isEqualTo("75")
    }

    @Test
    fun `a correction has its sign from the first digit`() {
        val correction = TypingRule(TypedField.CORRECTION, decimals = 2)

        assertThat(correction.type("1.25")).isEqualTo("+1.25")
        assertThat(correction.type("-0,5")).isEqualTo("\u22120,5")
        assertThat(numberOf("\u22120,5")).isEqualTo(-0.5)
        assertThat(numberOf("\u2212")).isNull()
    }
}
