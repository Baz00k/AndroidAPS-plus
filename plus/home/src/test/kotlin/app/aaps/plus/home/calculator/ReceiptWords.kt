package app.aaps.plus.home.calculator

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.Trend
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal val Trend.words: String
    get() = when (this) {
        Trend.RISING_FAST    -> "Rising fast"
        Trend.RISING         -> "Rising"
        Trend.RISING_SLOWLY  -> "Rising slowly"
        Trend.STEADY         -> "Steady"
        Trend.FALLING_SLOWLY -> "Falling slowly"
        Trend.FALLING        -> "Falling"
        Trend.FALLING_FAST   -> "Falling fast"
    }

internal val CarbsType.words: String
    get() = when (this) {
        CarbsType.BREAD -> "Normal"
        CarbsType.CAKE  -> "Cake"
        CarbsType.PIZZA -> "Pizza"
    }

internal fun CalculatorState.clock(minutes: Int): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(now + minutes * 60_000L))

internal fun timeWords(minutes: Int): String = when {
    minutes == 0 -> "Now"
    minutes > 0  -> "In $minutes min"
    else         -> "${-minutes} min ago"
}

/** What else it stands for, where one can choose. */
internal val CarbsType.example: String
    get() = when (this) {
        CarbsType.BREAD -> "Normal"
        CarbsType.CAKE  -> "Cake, or like it"
        CarbsType.PIZZA -> "Pizza, or other fatty food"
    }

/** Glucose against the usual target: what the temporary target changes is a line of its own, so that all lines add up. */
internal val CalculatorState.glucoseUnits: Double?
    get() = switch(CalculatorSwitch.GLUCOSE).units?.let { it - (switch(CalculatorSwitch.TEMPORARY_TARGET).units ?: 0.0) }

internal val CalculatorState.percentageUnits: Double?
    get() = if (subtotal == null || afterPercentage == null) null else afterPercentage - subtotal

/** The dose without what was changed by hand. */
internal val CalculatorState.suggested: Double?
    get() = sum?.let { min(maxBolus, max(0.0, ((it - correction) / pumpStep).roundToInt() * pumpStep)) }

@Composable
internal fun CalculatorState.targetWords(): String {
    val source = target.source
    val value = target.value ?: "--"
    return if (source is TargetSource.Temporary) listOfNotNull("${stringResource(source.reason)} $value", source.minutesLeft?.let { "$it min left" }).joinToString(" · ")
    else "None · target $value"
}

internal fun CalculatorState.carbsWords(): String? {
    if (carbs == 0) return null
    val later = laterCarbs
    val time = when {
        carbTime > 0 -> " in $carbTime min"
        carbTime < 0 -> " ${-carbTime} min ago"
        else         -> ""
    }
    return if (later == null) "$carbsNow g carbs$time" else "$carbsNow g${time.ifEmpty { " now" }}, ${later.grams} g later"
}

/** As short as a person writes it: "0.5", "4". */
internal fun plain(value: Double): String = String.format(Locale.US, "%.2f", abs(value)).trimEnd('0').trimEnd('.')

internal fun signedPlain(value: Double): String = (if (value < 0) "−" else "+") + plain(value)
