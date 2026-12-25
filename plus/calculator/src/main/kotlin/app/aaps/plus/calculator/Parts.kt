package app.aaps.plus.calculator

import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.objects.wizard.BolusWizard
import app.aaps.ui.compose.wizardDialog.WizardDialogUiState
import dev.zacsweers.metro.Inject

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
    /** The same, but below 0 when carbs are missing, and not limited. What the user wants in total differs from this by the correction. */
    val suggestedUncut: Double
)

/** Lets upstream's [BolusWizard] work out what its view model leaves out: lines that are off, and the dose without the correction. */
@Inject
class PartsReader(
    private val bolusWizardProvider: () -> BolusWizard,
    private val profileFunction: ProfileFunction,
    private val persistenceLayer: PersistenceLayer,
    private val dateUtil: DateUtil
) {

    internal suspend fun read(state: WizardDialogUiState, facts: Facts): Parts? {
        val profile = profileFunction.getProfile() ?: return null
        val target = persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now())
        suspend fun calculate(state: WizardDialogUiState): BolusWizard = bolusWizardProvider().doCalc(
            profile = profile,
            profileName = "",
            tempTarget = target,
            carbs = state.carbsType.carbsNow(state.carbs),
            cob = facts.carbsOnBoard?.takeIf { state.useCOB } ?: 0.0,
            bg = if (state.useBg) state.bg else 0.0,
            correction = 0.0,
            percentageCorrection = state.percentage,
            useBg = state.useBg,
            useCob = state.useCOB,
            includeBolusIOB = state.useIOB,
            includeBasalIOB = state.useIOB,
            useSuperBolus = false,
            useTT = state.useTT,
            useTrend = state.useTrend,
            useAlarm = false
        )

        val all = calculate(state.copy(useBg = true, useTT = true, useTrend = true, useCOB = true, useIOB = true)).data
        val usualTarget = if (target == null) all else calculate(state.copy(useBg = true, useTT = false)).data
        val suggested = calculate(state)
        return Parts(
            glucose = usualTarget.insulinFromBG,
            target = all.insulinFromBG - usualTarget.insulinFromBG,
            trend = all.insulinFromTrend,
            carbsOnBoard = all.insulinFromCOB,
            insulinOnBoard = -(all.insulinFromBolusIOB + all.insulinFromBasalIOB),
            suggested = suggested.insulinAfterConstraints,
            suggestedUncut = suggested.unclampedCalculatedInsulin
        )
    }
}
