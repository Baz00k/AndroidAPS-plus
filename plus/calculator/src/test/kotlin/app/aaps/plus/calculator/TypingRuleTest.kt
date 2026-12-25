package app.aaps.plus.calculator

import app.aaps.core.data.model.GlucoseUnit
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.util.Locale

internal class TypingRuleTest {

    private fun type(field: TypedField, keys: String, decimals: Int = 0): String = keys.fold("") { text, key -> accept(field, decimals, text, text + key) }

    @Test
    fun `no key for numbers is dropped in silence in a field of whole ones`() {
        for (field in listOf(TypedField.CARBS, TypedField.GLUCOSE)) for (keys in listOf("4.5", ".5", "8,6", "4 5", "1.2.3")) {
            assertThat(type(field, keys)).isEqualTo(keys)
            assertThat(flawOf(field, keys, decimals = 0, LimitUnit.GRAMS)).isEqualTo(Limit("", LimitUnit.GRAMS, Limit.Kind.WHOLE))
        }
        assertThat(type(TypedField.CARBS, "-4")).isEqualTo("\u22124")
        assertThat(type(TypedField.CARBS, "4-5")).isEqualTo("4\u22125")
        assertThat(type(TypedField.GLUCOSE, "1800")).isEqualTo("1800")
        assertThat(flawOf(TypedField.CARBS, "60", decimals = 0, LimitUnit.GRAMS)).isNull()
        assertThat(flawOf(TypedField.CARBS, "\u22124", decimals = 0, LimitUnit.GRAMS)!!.kind).isEqualTo(Limit.Kind.WHOLE)
        assertThat(flawOf(TypedField.CARB_TIME, "\u22124", decimals = 0, LimitUnit.MINUTES)).isNull()
        for (keys in listOf("4.5", "4\u22125")) assertThat(flawOf(TypedField.CARB_TIME, keys, decimals = 0, LimitUnit.MINUTES)!!.kind).isEqualTo(Limit.Kind.WHOLE)
        assertThat(flawOf(TypedField.CARBS, "60 ", decimals = 0, LimitUnit.GRAMS)).isNull()
    }

    @Test
    fun `nor in one with decimals, and what is no number is said`() {
        for (keys in listOf("1.2.3", "1 2", "1..")) {
            assertThat(type(TypedField.DOSE, keys, decimals = 2)).isEqualTo(keys)
            assertThat(flawOf(TypedField.DOSE, keys, decimals = 2, LimitUnit.INSULIN)).isEqualTo(Limit("", LimitUnit.INSULIN, Limit.Kind.NO_NUMBER))
        }
        for (text in listOf("1.25", "+1,2", "\u22120.5", ".", "+")) assertThat(flawOf(TypedField.DOSE, text, decimals = 2, LimitUnit.INSULIN)).isNull()
        assertThat(type(TypedField.DOSE, "1.0255", decimals = 3)).isEqualTo("1.025")
        // More than the field shows later would count unseen.
        assertThat(type(TypedField.GLUCOSE, "5.55", decimals = 1)).isEqualTo("5.5")
        assertThat(accept(TypedField.GLUCOSE, 1, "10.1", "5.55")).isEqualTo("10.1")
    }

    @Test
    fun `any key can be deleted again`() {
        for (keys in listOf("4.5", "1-234567", "1.2.3456")) {
            var text = type(TypedField.CARBS, keys)
            while (text.isNotEmpty()) {
                val less = text.dropLast(1)
                assertThat(accept(TypedField.CARBS, 0, text, less)).isEqualTo(less)
                text = less
            }
        }
        assertThat(accept(TypedField.CARBS, 0, "1\u2212234567", "1234567")).isEqualTo("1234567")
    }

    @Test
    fun `pasted text that is not a number is refused whole`() {
        assertThat(accept(TypedField.CARBS, 0, "20", "60 g")).isEqualTo("20")
        assertThat(accept(TypedField.CARBS, 0, "20", "75")).isEqualTo("75")
        assertThat(accept(TypedField.CARBS, 0, "4.", "60")).isEqualTo("60")
    }

    @Test
    fun `a correction has its sign from the first digit`() {
        assertThat(type(TypedField.CORRECTION, "1.25", decimals = 2)).isEqualTo("+1.25")
        assertThat(type(TypedField.CORRECTION, "-0,5", decimals = 2)).isEqualTo("\u22120,5")
        assertThat(numberOf("\u22120,5")).isEqualTo(-0.5)
        assertThat(type(TypedField.CORRECTION, ".5", decimals = 2)).isEqualTo("+.5")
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
        assertThat(type(TypedField.CORRECTION, "\u0661\u066b\u0665", decimals = 2)).isEqualTo("+1.5")
    }

    @Test
    fun `an empty field is no number, and one without a digit yet is 0`() {
        assertThat(numberOf("")).isNull()
        for (text in listOf(".", ",", "\u2212", "+", "+.")) assertThat(numberOf(text)).isEqualTo(0.0)
    }
}
