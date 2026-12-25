package app.aaps.plus.calculator

import app.aaps.core.data.format.NumberFormat

/** [DOSE] is the whole dose, in the place of [CORRECTION]. Only [signed] ones can lie below 0. */
enum class TypedField(internal val signed: Boolean = false) { CARBS, CORRECTION(signed = true), DOSE, GLUCOSE, CARB_TIME(signed = true), PERCENTAGE }

/**
 * What stands in a field after the user changed [before] to [wanted], in plain digits. All that the keys for numbers can type stands
 * there, and [flawOf] says when it is no number: a key dropped in silence would join the digits around it, 4.5 to 45.
 */
internal fun accept(field: TypedField, before: String, wanted: String): String {
    val plain = wanted.withPlainDigits().replace('-', MINUS)
    return when {
        !Regex("[0-9., +$MINUS]*").matches(plain) || plain.length > maxOf(LONGEST, before.length) -> before
        field != TypedField.CORRECTION                                                         -> plain
        // The plus came by itself with the first digit, and goes with the last one.
        plain == "+" && before.length > 1                                                      -> ""
        plain.isEmpty() || plain[0] == '+' || plain[0] == MINUS                                -> plain
        else                                                                                   -> "+$plain"
    }
}

/** Null when it is none, however many decimals it may have. */
internal fun numberOf(text: String): Double? = text.takeIf(NUMBER::matches)?.replace(MINUS, '-')?.replace(',', '.')?.toDouble()

/** Why [text] is no number for [field] with so many [decimals], whatever the limits are. An empty one is not wrong. */
internal fun flawOf(field: TypedField, text: String, decimals: Int, unit: LimitUnit): Limit? = when {
    text.isEmpty()                                                      -> null
    field.signed && (text == "+" || text == "$MINUS")                   -> Limit("", unit, Limit.Kind.UNFINISHED)
    decimals == 0 && !Regex("[+$MINUS]?[0-9]+").matches(text)           -> Limit("", unit, Limit.Kind.WHOLE)
    !NUMBER.matches(text)                                               -> Limit("", unit, Limit.Kind.NO_NUMBER)
    decimals == 0 && !field.signed && MINUS in text                     -> Limit("", unit, Limit.Kind.WHOLE)
    field == TypedField.DOSE && MINUS in text                           -> Limit(unitsText(0.0, decimals), unit, Limit.Kind.AT_LEAST)
    text.replace(',', '.').substringAfter('.', "").length > decimals    -> Limit("$decimals", unit, Limit.Kind.DECIMALS)
    else                                                                -> null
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
private val NUMBER = Regex("[+$MINUS]?([0-9]+[.,]?[0-9]*|[.,][0-9]+)")
private const val LONGEST = 10
private const val ARABIC_POINT = '\u066b'
