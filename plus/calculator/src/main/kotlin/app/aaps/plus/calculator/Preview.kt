package app.aaps.plus.calculator

import app.aaps.core.data.model.BolusWizardData
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.interfaces.bolus.MasterActionExecutor.WizardInputs
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.core.objects.wizard.BolusWizard
import dev.zacsweers.metro.Inject
import kotlin.math.abs

/** All that one [Preview] is worked out from. A typed [total] takes the place of the correction in [inputs]. */
internal data class Question(val inputs: WizardInputs, val total: Double?, val maxBolus: Double, val decimals: Int, val facts: Facts)

/** One question and its answer, which never part. [outcome] is null without a profile. */
internal class Preview(val question: Question, val outcome: Outcome?) {

    /** Set when a typed total cannot be given as it stands. Then it is not given at all. */
    val missed: Limit? = question.total?.let { total ->
        val dose = outcome?.dose
        if (dose == null || Round.isSame(dose, total)) return@let null
        val atLimit = abs(outcome.inputs.directCorrection) >= question.maxBolus || !Round.isSame(outcome.beforeLimit, dose)
        val kind = when {
            !atLimit     -> Limit.Kind.NEAREST
            dose < total -> Limit.Kind.AT_MOST
            else         -> Limit.Kind.AT_LEAST
        }
        Limit(unitsText(dose, question.decimals), LimitUnit.INSULIN, kind)
    }
}

/** [inputs] are exactly what this was worked out from, so they are what may be sent. */
internal class Outcome(val inputs: WizardInputs, val parts: Parts, val sum: Sum, private val wizard: BolusWizard) {

    /** In units: what will be given, after the limit. */
    val dose: Double get() = wizard.insulinAfterConstraints
    val beforeLimit: Double get() = wizard.calculatedTotalInsulin
    val carbs: Int get() = wizard.carbs

    fun recordLines(): List<ConfirmationLine> =
        wizard.buildConfirmationLines(advisor = false, eCarbsGrams = inputs.eCarbsGrams, eCarbsDelayMinutes = inputs.eCarbsDelayMinutes, eCarbsDurationHours = inputs.eCarbsDurationHours, forcedRecordOnly = true)

    suspend fun record() = wizard.executeRecordOnly(inputs.eCarbsGrams, inputs.eCarbsDelayMinutes, inputs.eCarbsDurationHours)
}

/** In units and before the percentage: what each line adds to the dose, or would add if it were switched on. */
internal data class Parts(
    /** Against the usual target. What a running temporary target changes in it is [target]. */
    val glucose: Double,
    val target: Double,
    val trend: Double,
    val carbsOnBoard: Double,
    val insulinOnBoard: Double,
    /** The dose without the correction. */
    val suggested: Double,
    /** In grams, also without it: who takes more insulin than suggested does not need fewer carbs. */
    val missingCarbs: Int,
    /** [suggested], but below 0 when carbs are missing, and not limited. */
    val suggestedUncut: Double
)

/**
 * Lets upstream's [BolusWizard] answer, called as the master calls it for the same inputs. The preview of upstream's view model
 * comes later than the entries and does not say which of them it belongs to, so nothing here reads it.
 */
@Inject
class Previewer(
    private val bolusWizardProvider: () -> BolusWizard,
    private val profileFunction: ProfileFunction,
    private val profileRepository: ProfileRepository,
    private val activePlugin: ActivePlugin,
    private val constraintsChecker: ConstraintsChecker,
    private val profileUtil: ProfileUtil,
    private val ch: ConcentrationHelper,
    private val aapsLogger: AAPSLogger
) {

    internal suspend fun read(question: Question): Preview {
        val inputs = question.inputs
        val chosen = inputs.profileName
        val profile = when {
            !question.facts.hasProfile -> null
            chosen == null             -> profileFunction.getProfile()
            else                       -> profileRepository.profile.value?.getSpecificProfile(chosen)?.let { ProfileSealed.Pure(it, activePlugin) }
        } ?: return Preview(question, outcome = null)
        val profileName = chosen ?: profileFunction.getProfileName()
        suspend fun calculate(inputs: WizardInputs) = calculate(inputs, question.facts, profile, profileName)

        val plain = inputs.copy(directCorrection = 0.0)
        val all = calculate(plain.copy(useBg = true, useTt = true, useTrend = true, useCob = true, useIob = true)).data
        val usualTarget = if (question.facts.target == null) all else calculate(plain.copy(useBg = true, useTt = false)).data
        val suggested = calculate(plain)
        val corrected = when (val total = question.total) {
            null -> inputs
            else -> {
                // From the unrounded dose, so that neither a rounding nor a little less insulin on board moves the total by a step.
                val missing = (total - suggested.data.unrounded()).coerceIn(-question.maxBolus, question.maxBolus)
                // No insulin at all needs nothing to make up for the insulin on board.
                inputs.copy(directCorrection = if (total == 0.0) minOf(missing, 0.0) else missing)
            }
        }
        val parts = Parts(
            glucose = usualTarget.insulinFromBG,
            target = all.insulinFromBG - usualTarget.insulinFromBG,
            trend = all.insulinFromTrend,
            carbsOnBoard = all.insulinFromCOB,
            insulinOnBoard = -(all.insulinFromBolusIOB + all.insulinFromBasalIOB),
            suggested = suggested.insulinAfterConstraints,
            missingCarbs = suggested.carbsEquivalent.toInt(),
            suggestedUncut = suggested.unclampedCalculatedInsulin
        )
        val whole = if (corrected == plain) suggested else calculate(corrected)
        return Preview(question, Outcome(corrected, parts, sum(whole, corrected, question.facts, trend = all.trend), whole))
    }

    /** What upstream keeps to itself of a calculation is read from what it would record of it. */
    private fun sum(wizard: BolusWizard, inputs: WizardInputs, facts: Facts, trend: Double): Sum {
        val record = wizard.createBolusCalculatorResult()
        return Sum(
            carbs = wizard.insulinFromCarbs,
            correction = inputs.directCorrection,
            uncut = wizard.unclampedCalculatedInsulin,
            dose = wizard.insulinAfterConstraints,
            step = ch.bolusStep(wizard.calculatedTotalInsulin),
            trend = profileUtil.fromMgdlToUnits(trend),
            target = profileUtil.fromMgdlToUnits(record.targetBGLow)..profileUtil.fromMgdlToUnits(record.targetBGHigh),
            targetIsTemporary = inputs.useTt && facts.target != null,
            ic = wizard.ic,
            isf = wizard.sens
        )
    }

    private suspend fun calculate(inputs: WizardInputs, facts: Facts, profile: Profile, profileName: String): BolusWizard = bolusWizardProvider().doCalc(
        profile, profileName, facts.target,
        constraintsChecker.applyCarbsConstraints(ConstraintObject(inputs.carbs, aapsLogger)).value(),
        facts.carbsOnBoard?.takeIf { inputs.useCob } ?: 0.0,
        inputs.bg, inputs.directCorrection, inputs.percentage, inputs.useBg, inputs.useCob, inputs.useIob, inputs.useIob,
        useSuperBolus = false, useTT = inputs.useTt, useTrend = inputs.useTrend, useAlarm = inputs.alarm, notes = inputs.notes, carbTime = inputs.carbTime
    )

    /** Only the correction for a typed total comes from this. Should upstream add up differently, the total is not met and nothing is given. */
    private fun BolusWizardData.unrounded(): Double =
        (insulinFromBG + insulinFromTrend + insulinFromCarbs + insulinFromCOB) * percentageCorrection / 100.0 - insulinFromBolusIOB - insulinFromBasalIOB
}
