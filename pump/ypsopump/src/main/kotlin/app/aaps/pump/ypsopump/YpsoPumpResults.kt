package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.pump.ypsopump.basal.ProfileCheck
import app.aaps.pump.ypsopump.basal.UnfitProfile
import app.aaps.pump.ypsopump.basal.text
import app.aaps.pump.ypsopump.bolus.BolusOutcome
import app.aaps.pump.ypsopump.bolus.BolusRefusal
import app.aaps.pump.ypsopump.bolus.ExtendedCancelOutcome
import app.aaps.pump.ypsopump.bolus.ExtendedRefusal
import app.aaps.pump.ypsopump.bolus.ExtendedStartOutcome
import app.aaps.pump.ypsopump.clock.ClockPart
import app.aaps.pump.ypsopump.clock.ClockRefusal
import app.aaps.pump.ypsopump.clock.ClockSetOutcome
import app.aaps.pump.ypsopump.link.KeyCheck
import app.aaps.pump.ypsopump.protocol.BolusBlock
import app.aaps.pump.ypsopump.protocol.YpsoLimits
import app.aaps.pump.ypsopump.tempbasal.Refusal
import app.aaps.pump.ypsopump.tempbasal.TempBasalOutcome
import java.math.BigDecimal
import java.math.MathContext
import java.time.format.DateTimeFormatter

class YpsoPumpResults(private val rh: ResourceHelper, private val ch: ConcentrationHelper, private val pumpEnactResultProvider: () -> PumpEnactResult) {

    fun clock(part: ClockPart, outcome: ClockSetOutcome): PumpEnactResult {
        val result = pumpEnactResultProvider().success(outcome.success).enacted(outcome is ClockSetOutcome.Set)
        return result.comment(
            when (outcome) {
                is ClockSetOutcome.Set      -> outcome.pumpAfter?.let { rh.gs(if (part == ClockPart.TIME) R.string.ypsopump_clock_time_set else R.string.ypsopump_clock_date_set, it.format(CLOCK_FORMAT)) }
                    ?: rh.gs(if (part == ClockPart.TIME) R.string.ypsopump_clock_time_set_not_read else R.string.ypsopump_clock_date_set_not_read)

                is ClockSetOutcome.Refused  -> when (val refusal = outcome.refusal) {
                    ClockRefusal.NoPump                 -> rh.gs(R.string.ypsopump_clock_no_pump)
                    ClockRefusal.RestartNotAcknowledged -> rh.gs(R.string.ypsopump_clock_restart)
                    is ClockRefusal.BolusRunning        -> rh.gs(if (refusal.block == BolusBlock.FAST) R.string.ypsopump_clock_standard_bolus else R.string.ypsopump_clock_extended_bolus)
                    is ClockRefusal.OutOfRange          -> rh.gs(R.string.ypsopump_clock_year, refusal.date.year)
                }

                is ClockSetOutcome.NotRead  -> rh.gs(R.string.ypsopump_clock_not_read)
                is ClockSetOutcome.NotSet   -> rh.gs(R.string.ypsopump_clock_not_set)
                is ClockSetOutcome.Unknown  -> rh.gs(R.string.ypsopump_clock_unknown)
                ClockSetOutcome.Abandoned   -> rh.gs(R.string.ypsopump_tbr_abandoned)
                ClockSetOutcome.NotDue      -> outcome.toString()
            }
        )
    }

    fun key(check: KeyCheck): PumpEnactResult = when (check) {
        is KeyCheck.Verified   -> of(true, R.string.ypsopump_key_verified)
        KeyCheck.NotAccepted   -> of(false, R.string.ypsopump_key_not_accepted)
        is KeyCheck.NotChecked -> of(false, R.string.ypsopump_key_not_checked)
    }

    fun of(success: Boolean, comment: Int): PumpEnactResult = pumpEnactResultProvider().success(success).comment(rh.gs(comment))

    fun bolus(outcome: BolusOutcome): PumpEnactResult {
        val result = pumpEnactResultProvider().success(outcome.success).enacted(false)
        return when (outcome) {
            is BolusOutcome.Given          -> result.enacted(true).bolusDelivered(outcome.centiUnits / CENTI).comment(rh.gs(R.string.ypsopump_bolus_given, insulin(outcome.centiUnits)))
            is BolusOutcome.Partly         -> result.enacted(outcome.givenCentiUnits > 0).bolusDelivered(outcome.givenCentiUnits / CENTI)
                .comment(rh.gs(R.string.ypsopump_bolus_partly, insulin(outcome.givenCentiUnits), insulin(outcome.requestedCentiUnits)))

            is BolusOutcome.Stopped        -> result.enacted(outcome.givenCentiUnits > 0).bolusDelivered(outcome.givenCentiUnits / CENTI)
                .comment(rh.gs(R.string.ypsopump_bolus_stopped, insulin(outcome.givenCentiUnits), insulin(outcome.requestedCentiUnits)))

            BolusOutcome.StoppedBeforeSent -> result.bolusDelivered(0.0).comment(rh.gs(R.string.ypsopump_bolus_stopped_before_sent))
            is BolusOutcome.NotGiven       -> result.bolusDelivered(0.0).comment(rh.gs(R.string.ypsopump_bolus_not_given))
            is BolusOutcome.Unknown        -> result.comment(rh.gs(R.string.ypsopump_bolus_unknown, insulin(outcome.requestedCentiUnits)))
            is BolusOutcome.Refused        -> result.comment(bolusRefusalText(outcome.refusal))
            is BolusOutcome.NotRead        -> result.comment(rh.gs(R.string.ypsopump_bolus_not_read))
            BolusOutcome.NotRecorded       -> result.comment(rh.gs(R.string.ypsopump_bolus_not_recorded))
            BolusOutcome.Abandoned         -> result.comment(rh.gs(R.string.ypsopump_tbr_abandoned))
        }
    }

    private fun bolusRefusalText(refusal: BolusRefusal): String = when (refusal) {
        is BolusRefusal.OutOfRange           -> rh.gs(
            R.string.ypsopump_bolus_out_of_range, insulin(YpsoLimits.BOLUS_STEP_CENTI_UNITS), insulin(YpsoLimits.STANDARD_BOLUS_MAX_CENTI_UNITS), ch.fromPump(PumpInsulin(refusal.units))
        )
        BolusRefusal.NoPump                  -> rh.gs(R.string.ypsopump_tbr_no_pump)
        BolusRefusal.RestartNotAcknowledged  -> rh.gs(R.string.ypsopump_tbr_restart)
        BolusRefusal.PumpStopped             -> rh.gs(R.string.ypsopump_tbr_pump_stopped)
        BolusRefusal.NoInsulin               -> rh.gs(R.string.ypsopump_tbr_no_insulin)
        is BolusRefusal.AboveLevel           -> rh.gs(R.string.ypsopump_bolus_above_level, insulin(refusal.levelCentiUnits))
        BolusRefusal.BolusRunning            -> rh.gs(R.string.ypsopump_bolus_running)
    }

    /** Insulin units, which the user reads, from centi-units of pump insulin. */
    private fun insulin(centiUnits: Number): Double = ch.fromPump(PumpInsulin(centiUnits.toDouble() / CENTI))

    fun tempBasal(outcome: TempBasalOutcome): PumpEnactResult {
        val result = pumpEnactResultProvider().success(outcome.success).enacted(false)
        val stoppedFirst = rh.gs(R.string.ypsopump_tbr_stopped_first)
        return when (outcome) {
            is TempBasalOutcome.Started      -> result.enacted(true).percent(outcome.percent).isPercent(true).duration(outcome.minutes)
                .comment(rh.gs(R.string.ypsopump_tbr_started, outcome.percent, outcome.minutes))

            is TempBasalOutcome.Kept         -> result.percent(outcome.percent).isPercent(true).duration(outcome.remainingMinutes)
                .comment(rh.gs(R.string.ypsopump_tbr_kept, outcome.percent, outcome.remainingMinutes))

            is TempBasalOutcome.Stopped      -> result.enacted(outcome.sent).isTempCancel(true).comment(rh.gs(R.string.ypsopump_tbr_stopped))
            is TempBasalOutcome.Refused      -> result.comment(refusalText(outcome.refusal))
            is TempBasalOutcome.OwnBasal     -> result.enacted(outcome.sent).isTempCancel(true).comment(refusalText(outcome.refusal))
            is TempBasalOutcome.NotRead      -> result.comment(rh.gs(R.string.ypsopump_tbr_not_read))
            is TempBasalOutcome.NotRecorded  -> result.comment(listOfNotNull(rh.gs(R.string.ypsopump_tbr_not_recorded), stoppedFirst.takeIf { outcome.stoppedFirst }).joinToString(" "))
            is TempBasalOutcome.NotStarted   -> result.comment(listOfNotNull(rh.gs(R.string.ypsopump_tbr_not_started), stoppedFirst.takeIf { outcome.stoppedFirst }).joinToString(" "))
            is TempBasalOutcome.StartUnknown -> result.comment(listOfNotNull(rh.gs(if (outcome.percent > 100) R.string.ypsopump_tbr_increase_unknown else R.string.ypsopump_tbr_start_unknown), stoppedFirst.takeIf { outcome.stoppedFirst }).joinToString(" "))
            is TempBasalOutcome.NotStopped   -> result.comment(rh.gs(R.string.ypsopump_tbr_not_stopped))
            is TempBasalOutcome.StopUnknown  -> result.comment(rh.gs(R.string.ypsopump_tbr_stop_unknown))
            TempBasalOutcome.Abandoned       -> result.comment(rh.gs(R.string.ypsopump_tbr_abandoned))
        }
    }

    private fun refusalText(refusal: Refusal): String = when (refusal) {
        is Refusal.OutOfRange            -> rh.gs(R.string.ypsopump_tbr_out_of_range, refusal.percent, refusal.minutes)
        is Refusal.AboveLimit            -> rh.gs(R.string.ypsopump_tbr_above_limit, refusal.percent)
        Refusal.NoPump                   -> rh.gs(R.string.ypsopump_tbr_no_pump)
        Refusal.ScheduleNotConfirmed     -> rh.gs(R.string.ypsopump_tbr_schedule_not_confirmed)
        Refusal.NoBaseRate               -> rh.gs(R.string.ypsopump_tbr_no_base_rate)
        is Refusal.ProfileNotSet         -> rh.gs(R.string.ypsopump_tbr_profile_not_set)
        Refusal.PumpStopped              -> rh.gs(R.string.ypsopump_tbr_pump_stopped)
        Refusal.NoInsulin                -> rh.gs(R.string.ypsopump_tbr_no_insulin)
        Refusal.RestartNotAcknowledged   -> rh.gs(R.string.ypsopump_tbr_restart)
        Refusal.ClockOff                 -> rh.gs(R.string.ypsopump_tbr_clock_off)
    }

    fun extendedStart(outcome: ExtendedStartOutcome): PumpEnactResult {
        val result = pumpEnactResultProvider().success(outcome.success).enacted(outcome.success)
        return result.comment(
            when (outcome) {
                ExtendedStartOutcome.Started         -> rh.gs(R.string.ypsopump_extended_started)
                is ExtendedStartOutcome.NotStarted   -> rh.gs(R.string.ypsopump_extended_not_started)
                is ExtendedStartOutcome.StartUnknown -> rh.gs(R.string.ypsopump_extended_start_unknown, insulin(outcome.centiUnits), outcome.minutes)
                is ExtendedStartOutcome.Refused      -> extendedRefusalText(outcome.refusal)
                is ExtendedStartOutcome.NotRead      -> rh.gs(R.string.ypsopump_extended_not_read)
                ExtendedStartOutcome.NotRecorded     -> rh.gs(R.string.ypsopump_extended_not_recorded)
                ExtendedStartOutcome.Abandoned       -> rh.gs(R.string.ypsopump_tbr_abandoned)
            }
        )
    }

    private fun extendedRefusalText(refusal: ExtendedRefusal): String = when (refusal) {
        is ExtendedRefusal.OutOfRange          -> rh.gs(
            R.string.ypsopump_extended_out_of_range, ch.fromPump(PumpInsulin(refusal.units)), refusal.minutes, insulin(YpsoLimits.BOLUS_STEP_CENTI_UNITS),
            insulin(YpsoLimits.EXTENDED_BOLUS_MAX_CENTI_UNITS), YpsoLimits.EXTENDED_BOLUS_MIN_MINUTES, YpsoLimits.EXTENDED_BOLUS_MAX_MINUTES, YpsoLimits.EXTENDED_BOLUS_MINUTE_STEP
        )
        ExtendedRefusal.NoPump                 -> rh.gs(R.string.ypsopump_tbr_no_pump)
        ExtendedRefusal.RestartNotAcknowledged -> rh.gs(R.string.ypsopump_tbr_restart)
        ExtendedRefusal.PumpStopped            -> rh.gs(R.string.ypsopump_tbr_pump_stopped)
        ExtendedRefusal.NoInsulin              -> rh.gs(R.string.ypsopump_tbr_no_insulin)
        is ExtendedRefusal.AboveLevel          -> rh.gs(R.string.ypsopump_bolus_above_level, insulin(refusal.levelCentiUnits))
        ExtendedRefusal.SlowBolusRunning       -> rh.gs(R.string.ypsopump_extended_running)
        ExtendedRefusal.AapsCountsOne          -> rh.gs(R.string.ypsopump_extended_counted)
    }

    fun extendedCancel(outcome: ExtendedCancelOutcome): PumpEnactResult {
        val result = pumpEnactResultProvider().success(outcome.success).enacted(outcome is ExtendedCancelOutcome.Stopped).isTempCancel(true)
        val heldText = rh.gs(R.string.ypsopump_extended_still_held)
        return result.comment(
            when (outcome) {
                is ExtendedCancelOutcome.Stopped        -> listOfNotNull(rh.gs(R.string.ypsopump_extended_stopped), heldText.takeIf { outcome.holdsRunning }).joinToString(" ")
                is ExtendedCancelOutcome.NothingRunning -> listOfNotNull(rh.gs(R.string.ypsopump_extended_nothing_running), heldText.takeIf { outcome.holdsRunning }).joinToString(" ")
                is ExtendedCancelOutcome.NotStopped     -> rh.gs(R.string.ypsopump_extended_not_stopped)
                is ExtendedCancelOutcome.StopUnknown    -> rh.gs(R.string.ypsopump_extended_stop_unknown)
                is ExtendedCancelOutcome.NotRead        -> rh.gs(R.string.ypsopump_extended_not_read)
                ExtendedCancelOutcome.Abandoned         -> rh.gs(R.string.ypsopump_tbr_abandoned)
            }
        )
    }

    /** [cancelled] raises no alarm in core. */
    fun profile(check: ProfileCheck, cancelled: Boolean = false): PumpEnactResult {
        val reason = when (check) {
            ProfileCheck.Set              -> return pumpEnactResultProvider().success(true).enacted(false).comment(rh.gs(R.string.ypsopump_no_basal_program))
            ProfileCheck.NotRead          -> rh.gs(R.string.ypsopump_basal_not_read)
            ProfileCheck.NotConfirmed     -> rh.gs(R.string.ypsopump_basal_not_confirmed)
            is ProfileCheck.Differs       -> check.text(rh)
            is ProfileCheck.Unfit         -> unfitText(check.reason)
        }
        return pumpEnactResultProvider().success(false).enacted(false).cancelled(cancelled).comment(reason)
    }

    private fun unfitText(reason: UnfitProfile): String = when (reason) {
        UnfitProfile.NotFromMidnight   -> rh.gs(R.string.ypsopump_profile_not_from_midnight)
        is UnfitProfile.OffTheHour     -> rh.gs(R.string.ypsopump_profile_off_the_hour, reason.secondsOfDay.joinToString(", ") { "%02d:%02d".format(it / 3600, it / 60 % 60) })
        is UnfitProfile.OutOfRange     -> rh.gs(R.string.ypsopump_profile_out_of_range, rates(reason.rates))
    }

    private fun rates(rates: List<Double>): String = rates.joinToString(", ") { BigDecimal(it).round(MathContext(8)).stripTrailingZeros().toPlainString() }

    private companion object {

        const val CENTI = 100.0

        val CLOCK_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
