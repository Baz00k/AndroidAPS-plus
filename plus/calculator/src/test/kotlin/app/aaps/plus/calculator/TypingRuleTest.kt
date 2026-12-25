package app.aaps.plus.calculator

import app.aaps.core.data.model.GlucoseUnit
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.util.Locale

internal class TypingRuleTest {

    private fun type(field: TypedField, keys: String): String = keys.fold("") { text, key -> accept(field, text, text + key) }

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
    }

    @Test
    fun `nor in one with decimals, and what is no number is said`() {
        for (keys in listOf("1.2.3", "1 2", "1..")) {
            assertThat(type(TypedField.DOSE, keys)).isEqualTo(keys)
            assertThat(flawOf(TypedField.DOSE, keys, decimals = 2, LimitUnit.INSULIN)).isEqualTo(Limit("", LimitUnit.INSULIN, Limit.Kind.NO_NUMBER))
        }
        for (text in listOf("1.25", "+1,2", "\u22120.5", ".5", "5.", "0")) assertThat(flawOf(TypedField.CORRECTION, text, decimals = 2, LimitUnit.INSULIN)).isNull()
        for (text in listOf(".", ",", "+.", "\u2212.")) assertThat(flawOf(TypedField.CORRECTION, text, decimals = 2, LimitUnit.INSULIN)!!.kind).isEqualTo(Limit.Kind.NO_NUMBER)
        for (text in listOf("\u22120", "\u22124")) assertThat(flawOf(TypedField.DOSE, text, decimals = 2, LimitUnit.INSULIN)).isEqualTo(Limit("0.00", LimitUnit.INSULIN, Limit.Kind.AT_LEAST))
    }

    @Test
    fun `more decimals than the field shows later are refused aloud`() {
        assertThat(type(TypedField.GLUCOSE, "5.55")).isEqualTo("5.55")
        assertThat(flawOf(TypedField.GLUCOSE, "5.55", decimals = 1, LimitUnit.MMOL)).isEqualTo(Limit("1", LimitUnit.MMOL, Limit.Kind.DECIMALS))
        assertThat(flawOf(TypedField.CORRECTION, "+1,234", decimals = 2, LimitUnit.INSULIN)).isEqualTo(Limit("2", LimitUnit.INSULIN, Limit.Kind.DECIMALS))
        assertThat(flawOf(TypedField.CORRECTION, "+1,234", decimals = 3, LimitUnit.INSULIN)).isNull()
    }

    @Test
    fun `a sign alone is on the way to a number where there can be one`() {
        for (sign in listOf("+", "\u2212")) {
            for (field in listOf(TypedField.CORRECTION, TypedField.CARB_TIME)) assertThat(flawOf(field, sign, decimals = 0, LimitUnit.INSULIN)!!.kind).isEqualTo(Limit.Kind.UNFINISHED)
            assertThat(flawOf(TypedField.DOSE, sign, decimals = 2, LimitUnit.INSULIN)!!.kind).isEqualTo(Limit.Kind.NO_NUMBER)
        }
        // The plus that came by itself goes with the last digit.
        assertThat(accept(TypedField.CORRECTION, "+1", "+")).isEmpty()
    }

    @Test
    fun `any key can be deleted again`() {
        for (keys in listOf("4.5", "1-234567", "1.2.3456")) {
            var text = type(TypedField.CARBS, keys)
            while (text.isNotEmpty()) {
                val less = text.dropLast(1)
                assertThat(accept(TypedField.CARBS, text, less)).isEqualTo(less)
                text = less
            }
        }
        assertThat(accept(TypedField.CARBS, "1\u2212234567", "1234567")).isEqualTo("1234567")
    }

    @Test
    fun `pasted text that is not a number is refused whole`() {
        assertThat(accept(TypedField.CARBS, "20", "60 g")).isEqualTo("20")
        assertThat(accept(TypedField.CARBS, "20", "75")).isEqualTo("75")
        assertThat(accept(TypedField.CARBS, "4.", "60")).isEqualTo("60")
    }

    @Test
    fun `a correction has its sign from the first digit`() {
        assertThat(type(TypedField.CORRECTION, "1.25")).isEqualTo("+1.25")
        assertThat(type(TypedField.CORRECTION, "-0,5")).isEqualTo("\u22120,5")
        assertThat(numberOf("\u22120,5")).isEqualTo(-0.5)
        assertThat(type(TypedField.CORRECTION, ".5")).isEqualTo("+.5")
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
        assertThat(type(TypedField.CORRECTION, "\u0661\u066b\u0665")).isEqualTo("+1.5")
    }

    @Test
    fun `what has no digit is no number and not 0`() {
        for (text in listOf("", ".", ",", "\u2212", "+", "+.")) assertThat(numberOf(text)).isNull()
    }
}
