package app.aaps.plus.calculator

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
        Regex(if (decimals == 0) "$sign\\d{0,$whole}" else "$sign\\d{0,$whole}([.,]\\d{0,$decimals})?")
    }

    /** After a refused point, "1.5" would go on as 15. */
    private var broken = false

    /** What stands in the field after the user changed [before] to [wanted]. */
    fun accept(before: String, wanted: String): String {
        val signed = wanted.replace('-', MINUS).let { if (field == TypedField.CORRECTION && it.firstOrNull()?.isDigit() == true) "+$it" else it }
        if (wanted.length <= before.length) broken = false
        if (broken) return before
        if (shape.matches(signed)) return signed
        broken = before.isNotEmpty() && wanted.length == before.length + 1 && wanted.count(Char::isDigit) == before.count(Char::isDigit)
        return before
    }

    fun left() {
        broken = false
    }
}

/** Null while there is no digit yet. */
internal fun numberOf(text: String): Double? = text.replace(MINUS, '-').replace(',', '.').toDoubleOrNull()

internal const val MINUS = '\u2212'
