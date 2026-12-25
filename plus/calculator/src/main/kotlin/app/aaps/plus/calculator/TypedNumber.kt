package app.aaps.plus.calculator

import app.aaps.core.data.format.NumberFormat

/** [DOSE] is the whole dose, in the place of [CORRECTION]. */
enum class TypedField { CARBS, CORRECTION, DOSE, GLUCOSE, CARB_TIME, PERCENTAGE }

/**
 * What stands in a field after the user changed [before] to [wanted], in plain digits. All that the keys for numbers can type stands
 * there, also when it makes no number, which [flawOf] then says: a key dropped in silence would join the digits around it, 4.5 to 45.
 * Refused are other characters and more digits than any number here has.
 */
internal fun accept(field: TypedField, decimals: Int, before: String, wanted: String): String {
    val plain = wanted.withPlainDigits().replace('-', MINUS).trimStart()
    val text = if (field == TypedField.CORRECTION && plain.isNotEmpty() && plain[0] != '+' && plain[0] != MINUS) "+$plain" else plain
    val fits = Regex("[+$MINUS]?[0-9]{0,4}([.,][0-9]{0,${if (decimals == 0) 2 else decimals}})? *")
    return when {
        !Regex("[0-9., +$MINUS]*").matches(text)                                 -> before
        // Deleting always goes, also where it joins two parts to a long number.
        text.length < before.length && !NUMBER.matches(before)                   -> text
        if (NUMBER.matches(text)) fits.matches(text) else text.length <= LONGEST -> text
        else                                                                     -> before
    }
}

/** Null while nothing is typed, when the placeholder counts. What has no digit yet counts 0. */
internal fun numberOf(text: String): Double? = if (text.isEmpty()) null else text.trim().replace(MINUS, '-').replace(',', '.').toDoubleOrNull() ?: 0.0

/** Why [text] is no number for [field] with so many [decimals], whatever the limits are. */
internal fun flawOf(field: TypedField, text: String, decimals: Int, unit: LimitUnit): Limit? = when {
    decimals == 0 && !(if (field == TypedField.CARB_TIME) SIGNED else UNSIGNED).matches(text) -> Limit("", unit, Limit.Kind.WHOLE)
    !NUMBER.matches(text) -> Limit("", unit, Limit.Kind.NO_NUMBER)
    else -> null
}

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
private val NUMBER = Regex("[+$MINUS]?[0-9]*([.,][0-9]*)? *")
private val SIGNED = Regex("[+$MINUS]?[0-9]* *")
private val UNSIGNED = Regex("[0-9]* *")
private const val LONGEST = 10
private const val ARABIC_POINT = '\u066b'
