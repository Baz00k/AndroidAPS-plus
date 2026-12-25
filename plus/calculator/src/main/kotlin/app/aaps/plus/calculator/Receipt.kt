package app.aaps.plus.calculator

import androidx.compose.runtime.Immutable
import app.aaps.core.data.model.GlucoseUnit
import kotlin.math.pow
import kotlin.math.roundToInt

/** How the dose comes about. Lines that are not [ReceiptLine.isTotal] add up, as printed, to the totals under them. */
@Immutable
data class Receipt(
    val lines: List<ReceiptLine>,
    val target: String,
    val targetIsTemporary: Boolean,
    /** In grams. */
    val covers: String,
    /** In the user's glucose unit. */
    val lowers: String,
    val carbsLater: CarbsLater?
)

enum class ReceiptPart {
    CARBS, GLUCOSE, TARGET, TREND, CARBS_ON_BOARD, SUBTOTAL, PERCENTAGE, INSULIN_ON_BOARD, CORRECTION, ROUNDING, SUGGESTED, LIMIT, BELOW_ZERO, DOSE;

    val isTotal: Boolean get() = this == SUBTOTAL || this == SUGGESTED || this == BELOW_ZERO || this == DOSE
}

@Immutable
data class ReceiptLine(val part: ReceiptPart, val amount: ReceiptAmount, val detail: String = "")

@Immutable
sealed interface ReceiptAmount {

    /** As printed, counted in its last decimal: 125 is 1.25 with two of them. */
    data class Counted(val printed: Int) : ReceiptAmount
    data object Off : ReceiptAmount
    data object Unknown : ReceiptAmount
}

/** One calculation by upstream. Units are of insulin. */
internal data class Sum(
    val carbs: Double,
    val correction: Double,
    /** In the pump's step and below 0 when carbs are missing. */
    val uncut: Double,
    val dose: Double,
    val step: Double,
    val trend: Double,
    val target: ClosedFloatingPointRange<Double>,
    val targetIsTemporary: Boolean,
    val ic: Double,
    val isf: Double
)

/** The lines of the screen, then what the screen leaves out. Every printed figure is rounded, and [ReceiptPart.ROUNDING] takes what that and the pump's step leave. */
internal fun receipt(state: CalculatorState, sum: Sum, parts: Parts, carbsOnBoard: Double?, units: GlucoseUnit): Receipt {
    val scale = 10.0.pow(state.decimals)
    // As the screen prints it, or a line would differ there by its last digit.
    fun Double.rounded() = ((numberOf(signedUnitsText(this, state.decimals)) ?: 0.0) * scale).roundToInt()
    val suggestedUncut = parts.suggestedUncut
    val lines = mutableListOf<ReceiptLine>()
    var printed = 0
    fun part(part: ReceiptPart, value: Int, detail: String = "") {
        printed += value
        lines += ReceiptLine(part, ReceiptAmount.Counted(value), detail)
    }

    fun total(part: ReceiptPart, value: Int, detail: String = "") = lines.add(ReceiptLine(part, ReceiptAmount.Counted(value), detail))
    fun roundTo(value: Double) {
        if (printed != value.rounded()) part(ReceiptPart.ROUNDING, value.rounded() - printed, plainText(sum.step))
    }

    fun counted(part: ReceiptPart, line: CountedLine, detail: String = "") = when {
        line.units == null -> lines.add(ReceiptLine(part, ReceiptAmount.Unknown, detail))
        !line.on           -> lines.add(ReceiptLine(part, ReceiptAmount.Off, detail))
        else               -> part(part, line.units.rounded(), detail)
    }

    part(ReceiptPart.CARBS, sum.carbs.rounded(), "${state.carbsNow}")
    counted(ReceiptPart.GLUCOSE, state.glucoseLine)
    state.target?.let { counted(ReceiptPart.TARGET, it.line, it.value) }
    counted(ReceiptPart.TREND, state.trend, if (state.trend.available) signedGlucoseText(sum.trend, units) else "")
    counted(ReceiptPart.CARBS_ON_BOARD, state.carbsOnBoard, carbsOnBoard?.let { "${it.roundToInt()}" }.orEmpty())
    if (state.percentage != 100) {
        total(ReceiptPart.SUBTOTAL, printed)
        val scaled = sum.carbs + listOfNotNull(state.glucoseLine, state.target?.line, state.trend, state.carbsOnBoard).filter { it.on }.sumOf { it.units ?: 0.0 }
        part(ReceiptPart.PERCENTAGE, (scaled * (state.percentage - 100) / 100).rounded(), "${state.percentage}")
    }
    counted(ReceiptPart.INSULIN_ON_BOARD, state.insulinOnBoard)
    if (sum.correction.rounded() != 0) {
        if (suggestedUncut > 0) {
            roundTo(suggestedUncut)
            total(if (suggestedUncut > state.maxBolus) ReceiptPart.SUBTOTAL else ReceiptPart.SUGGESTED, printed)
        }
        // Beside a total it is what the total leaves, whose own rounding says nothing more.
        part(ReceiptPart.CORRECTION, if (state.total != null) sum.uncut.rounded() - printed else sum.correction.rounded())
    }
    roundTo(sum.uncut)
    if (sum.uncut.rounded() < 0) total(ReceiptPart.BELOW_ZERO, printed, if (parts.missingCarbs > 0) "${parts.missingCarbs}" else "")
    else if (printed != sum.dose.rounded()) part(ReceiptPart.LIMIT, sum.dose.rounded() - printed, mostUnitsText(state.maxBolus, state.decimals))
    total(ReceiptPart.DOSE, sum.dose.rounded())

    val low = glucoseText(sum.target.start, units)
    val high = glucoseText(sum.target.endInclusive, units)
    return Receipt(
        lines = lines,
        target = if (low == high) low else "$low\u2013$high",
        targetIsTemporary = sum.targetIsTemporary,
        covers = plainText(sum.ic, decimals = 2),
        lowers = if (units == GlucoseUnit.MGDL) glucoseText(sum.isf, units) else plainText(sum.isf, decimals = 2),
        carbsLater = state.carbsLater
    )
}
