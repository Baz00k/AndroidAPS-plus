package app.aaps.plus.home.calculator

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.TT
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.wizard.BolusWizard
import app.aaps.plus.home.shots.SHOT_NOW
import app.aaps.plus.home.shots.profileUtil
import kotlinx.coroutines.runBlocking
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** What goes into the sum. Glucose values and [isf] are in mg/dL, whatever the user's unit. A null value counts for nothing. */
internal data class CalculationInput(
    val glucose: Double?,
    val targetLow: Double,
    val targetHigh: Double,
    val temporaryTarget: Double? = null,
    val isf: Double,
    val ic: Double,
    /** In 5 minutes. */
    val change: Double? = null,
    val carbs: Int = 0,
    val carbsOnBoard: Double? = null,
    val bolusIob: Double = 0.0,
    val basalIob: Double = 0.0,
    val percentage: Int = 100,
    val correction: Double = 0.0,
    val pumpStep: Double = 0.05,
    val maxBolus: Double = 10.0
)

/** Upstream's [BolusWizard] does the arithmetic, so that the pictures show what AAPS would. [on] are the switches that count. */
internal fun calculate(input: CalculationInput, on: Set<CalculatorSwitch>, mmol: Boolean): BolusWizard {
    val unit = if (mmol) Constants.MGDL_TO_MMOLL else 1.0
    val profile = mock<Profile> {
        on { getTargetLowMgdl() } doReturn input.targetLow
        on { getTargetHighMgdl() } doReturn input.targetHigh
        on { getIsfMgdlTimeFromMidnight(any()) } doReturn input.isf
        on { getIc() } doReturn input.ic
    }
    val board = mock<IobCobCalculator>()
    whenever { board.calculateIobFromBolus() } doReturn IobTotal(SHOT_NOW, iob = input.bolusIob)
    whenever { board.calculateIobFromTempBasalsIncludingConvertedExtended() } doReturn IobTotal(SHOT_NOW, basaliob = input.basalIob)
    // Without results of the loop the ISF is that of the profile.
    val records = mock<PersistenceLayer>()
    whenever { records.getLoopSensitivities(any(), any()) } doReturn emptyList()
    val limits = mock<ConstraintsChecker> {
        on { applyBolusConstraints(any()) } doAnswer { ConstraintObject(minOf(input.maxBolus, it.getArgument<Constraint<Double>>(0).value()), mock()) }
    }
    val wizard = BolusWizard(
        aapsLogger = mock(),
        rh = mock(),
        preferences = mock(),
        profileFunction = mock(),
        profileUtil = profileUtil(mmol),
        constraintChecker = limits,
        iobCobCalculator = board,
        dateUtil = mock<DateUtil> { on { now() } doReturn SHOT_NOW },
        config = mock(),
        uel = mock(),
        automation = mock(),
        eatReminder = mock(),
        glucoseStatusProvider = mock<GlucoseStatusProvider> { on { glucoseStatusData } doReturn input.change?.let { GlucoseStatusSMB(input.glucose ?: 0.0, shortAvgDelta = it) } },
        persistenceLayer = records,
        ch = mock<ConcentrationHelper> { on { bolusStep(any()) } doReturn input.pumpStep }
    )
    val insulin = CalculatorSwitch.INSULIN_ON_BOARD in on
    return runBlocking {
        wizard.doCalc(
            profile = profile,
            profileName = "",
            tempTarget = input.temporaryTarget?.let { TT(timestamp = SHOT_NOW, reason = TT.Reason.ACTIVITY, highTarget = it, lowTarget = it, duration = 3_600_000) },
            carbs = input.carbs,
            cob = input.carbsOnBoard ?: 0.0,
            bg = (input.glucose ?: 0.0) * unit,
            correction = input.correction,
            percentageCorrection = input.percentage,
            useBg = CalculatorSwitch.GLUCOSE in on,
            useCob = CalculatorSwitch.CARBS_ON_BOARD in on,
            includeBolusIOB = insulin,
            includeBasalIOB = insulin,
            useSuperBolus = false,
            useTT = CalculatorSwitch.TEMPORARY_TARGET in on,
            useTrend = CalculatorSwitch.TREND in on,
            useAlarm = false
        )
    }
}
