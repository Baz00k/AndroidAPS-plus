package app.aaps.plus.home

import androidx.compose.runtime.Immutable
import app.aaps.core.interfaces.pump.BolusProgressState

/** The bolus the loop gives, or gave last. Amounts are in units of insulin. */
@Immutable
sealed interface AutomaticBolus {

    val amount: Double?

    /** The pump has not reported any insulin yet. */
    data class Waiting(override val amount: Double) : AutomaticBolus

    data class Running(override val amount: Double, val given: Double, val complete: Boolean) : AutomaticBolus

    /**
     * Whether the pump stops is known only when the bolus has ended. A stop can be lost, so it can be sent [again], but not
     * by the second tap of a double tap: some drivers would drop the first stop for it.
     */
    data class StopSent(override val amount: Double?, val again: Boolean = false) : AutomaticBolus

    /** The pump still works on it, but nothing tells how far it is. */
    data class ProgressUnknown(override val amount: Double?) : AutomaticBolus

    /** [recorded] is null while no record is known to be of this bolus. That does not mean that nothing was given. */
    data class Ended(override val amount: Double?, val recorded: Double?) : AutomaticBolus
}

/**
 * [delivering] is true until the pump's command has ended. [progress] can go away before that: upstream drops it when a
 * running automatic bolus is stopped, whether or not the pump stops.
 */
internal fun AutomaticBolus?.next(progress: BolusProgressState?, delivering: Boolean, stopAsked: Boolean, given: (BolusProgressState) -> Double): AutomaticBolus? {
    val automatic = progress?.takeIf { it.isSMB && !it.isPriming }
    val lastAmount = this?.takeUnless { it is AutomaticBolus.Ended }?.amount
    return when {
        automatic != null -> when {
            automatic.stopPressed                                -> AutomaticBolus.StopSent(automatic.insulin)
            automatic.percent <= 0 && automatic.delivered.cU <= 0 -> AutomaticBolus.Waiting(automatic.insulin)
            else                                                 -> AutomaticBolus.Running(automatic.insulin, given(automatic), complete = automatic.percent >= 100)
        }

        delivering        -> if (stopAsked) AutomaticBolus.StopSent(lastAmount) else AutomaticBolus.ProgressUnknown(lastAmount)
        this == null      -> null
        this is AutomaticBolus.Ended -> this
        else              -> AutomaticBolus.Ended(amount, recorded = null)
    }
}
