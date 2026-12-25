package app.aaps.plus.calculator

import app.aaps.core.data.model.GlucoseUnit
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.util.Locale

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
    }

    @Test
    fun `a point before the first digit never makes it a whole number`() {
        for (point in listOf(".5", ",5")) assertThat(TypingRule(TypedField.CARBS, decimals = 0).type(point)).isEmpty()
        assertThat(numberOf(TypingRule(TypedField.CORRECTION, decimals = 2).type(".5"))).isEqualTo(0.5)
    }

    @Test
    fun `after a refused point a pasted number and one from a button go on`() {
        val pasted = TypingRule(TypedField.CARBS, decimals = 0)
        assertThat(pasted.type("4.")).isEqualTo("4")
        assertThat(pasted.accept("4", "60")).isEqualTo("60")
        assertThat(pasted.type("4.")).isEqualTo("4")
        assertThat(pasted.accept("4", "455")).isEqualTo("4")

        val button = TypingRule(TypedField.CARBS, decimals = 0)
        button.type(".")
        button.startAnew()
        assertThat(button.type("5")).isEqualTo("5")
    }

    @Test
    fun `fields have plain digits in every language and read those of any`() {
        val before = Locale.getDefault()
        try {
            for (language in listOf("ar-EG", "fa", "mr", "de", "en")) {
                Locale.setDefault(Locale.forLanguageTag(language))
                for (text in listOf(unitsText(6.5), glucoseText(6.5, GlucoseUnit.MMOL), plainText(6.5))) {
                    assertThat(numberOf(text)).isEqualTo(6.5)
                    assertThat(text).matches("[0-9][.,][0-9]+")
                }
            }
        } finally {
            Locale.setDefault(before)
        }
        assertThat(TypingRule(TypedField.CORRECTION, decimals = 2).type("\u0661\u066b\u0665")).isEqualTo("+1.5")
    }

    @Test
    fun `an empty field is no number, and one without a digit yet is 0`() {
        assertThat(numberOf("")).isNull()
        for (text in listOf(".", ",", "\u2212", "+", "+.")) assertThat(numberOf(text)).isEqualTo(0.0)
    }
}
