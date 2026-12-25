package app.aaps.plus.calculator

import app.aaps.core.data.format.NumberFormat

/** [DOSE] is the whole dose. What it differs from the suggested one becomes the correction. */
enum class TypedField { CARBS, CORRECTION, DOSE, GLUCOSE }

/** What one field takes in while it is typed. It keeps apart what was typed from what a refused key would make of it. */
internal class TypingRule(private val field: TypedField, private val decimals: Int) {

    private val shape: Regex = run {
        val whole = when (field) {
            TypedField.CARBS -> 4
            else             -> 3
        }
        val sign = if (field == TypedField.CORRECTION) "[+$MINUS]?" else ""
        Regex(if (decimals == 0) "$sign[0-9]{0,$whole}" else "$sign[0-9]{0,$whole}([.,][0-9]{0,$decimals})?")
    }

    /** After a refused point, "1.5" would go on as 15 and ".5" as 5. */
    private var broken = false

    /** What stands in the field after the user changed [before] to [wanted], in plain digits. */
    fun accept(before: String, wanted: String): String {
        val plain = wanted.withPlainDigits().replace('-', MINUS)
        val signed = if (field == TypedField.CORRECTION && plain.firstOrNull()?.isDigit() == true) "+$plain" else plain
        val added = wanted.length - before.length
        val joins = before.isNotEmpty() && wanted.commonPrefixWith(before).length + wanted.commonSuffixWith(before).length >= before.length
        // Taken back, or pasted over: that is no longer the number the refused key belonged to.
        if (added <= 0 || !joins && (added > 1 || before.isNotEmpty())) broken = false
        if (broken) return before
        if (shape.matches(signed)) return signed
        broken = added == 1 && wanted.count(Char::isDigit) == before.count(Char::isDigit)
        return before
    }

    /** The field was left, or something else wrote into it. */
    fun startAnew() {
        broken = false
    }
}

/** Null while nothing is typed, when the placeholder counts. What is no number yet counts 0. */
internal fun numberOf(text: String): Double? = if (text.isEmpty()) null else text.replace(MINUS, '-').replace(',', '.').toDoubleOrNull() ?: 0.0

/** For fields: digits every keyboard has and [numberOf] reads, with the decimal sign of the language where that is one of the two. */
internal fun NumberFormat.plain(value: Double): String = format(value).withPlainDigits()

private fun String.withPlainDigits(): String = map {
    when {
        it.isDigit()       -> it.digitToInt().digitToChar()
        it == ARABIC_POINT -> '.'
        else               -> it
    }
}.joinToString("")

internal const val MINUS = '\u2212'
private const val ARABIC_POINT = '\u066b'
