package app.aaps.plus.calculator

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.extensions.valueToUnits
import app.aaps.core.objects.runningMode.PumpCommandGate
import app.aaps.core.objects.runningMode.RunningModeGuard
import dev.zacsweers.metro.Inject

/** What upstream's view model reads once at opening, or takes for 0 when it is not known. Glucose is in the user's unit. */
internal data class Facts(
    val now: Long,
    /** The newest one, however old. */
    val reading: Reading?,
    val marks: ClosedFloatingPointRange<Double>,
    val trendKnown: Boolean,
    /** In grams, null when not known. */
    val carbsOnBoard: Double?,
    val hasProfile: Boolean,
    /** Of a running temporary target. */
    val temporaryTarget: String?,
    val recordOnly: RecordOnly?
) {

    val freshReading: Reading? get() = reading?.takeUnless { it.isOld(now) }

    /** Upstream's preview knows of none of these by itself. */
    fun changesPreview(before: Facts): Boolean = trendKnown != before.trendKnown || carbsOnBoard != before.carbsOnBoard ||
        hasProfile != before.hasProfile || temporaryTarget != before.temporaryTarget || T.msecs(now).mins() != T.msecs(before.now).mins()
}

internal data class Reading(val value: Double, val timestamp: Long) {

    fun ageMinutes(now: Long): Int = T.msecs((now - timestamp).coerceAtLeast(0)).mins().toInt()
    fun isOld(now: Long): Boolean = ageMinutes(now) >= Constants.OLD_BG_MINUTES || isAhead(now)

    /**
     * After the clock was set back, this one stays the newest however old it gets. Upstream's loop refuses it from the same limit
     * on, although `actualBg()` takes it for current.
     */
    fun isAhead(now: Long): Boolean = timestamp - now > T.mins(MOST_AHEAD_MINUTES).msecs()

    private companion object {

        const val MOST_AHEAD_MINUTES = 5L
    }
}

@Inject
class FactsReader(
    private val iobCobCalculator: IobCobCalculator,
    private val glucoseStatusProvider: GlucoseStatusProvider,
    private val profileFunction: ProfileFunction,
    private val profileRepository: ProfileRepository,
    private val profileUtil: ProfileUtil,
    private val persistenceLayer: PersistenceLayer,
    private val runningModeGuard: RunningModeGuard,
    private val activePlugin: ActivePlugin,
    private val preferences: Preferences,
    private val dateUtil: DateUtil
) {

    internal suspend fun read(): Facts {
        val now = dateUtil.now()
        val units = profileFunction.getUnits()
        val reading = iobCobCalculator.ads.lastBg()?.let { Reading(it.valueToUnits(units), it.timestamp) }
        val target = persistenceLayer.getTemporaryTargetActiveAt(now)
        val refusal = runningModeGuard.rejectionMessage(PumpCommandGate.CommandKind.BOLUS)
        val carbsOnBoard = iobCobCalculator.getCobInfo("Calculator").displayCob
        val hasProfile = profileFunction.getProfile() != null && profileRepository.profile.value != null
        return Facts(
            now = now,
            reading = reading,
            marks = preferences.get(UnitDoubleKey.OverviewLowMark)..preferences.get(UnitDoubleKey.OverviewHighMark),
            trendKnown = glucoseStatusProvider.glucoseStatusData != null && reading?.isAhead(now) != true,
            carbsOnBoard = carbsOnBoard,
            hasProfile = hasProfile,
            temporaryTarget = target?.let { profileUtil.toTargetRangeString(it.lowTarget, it.highTarget, GlucoseUnit.MGDL) },
            recordOnly = when {
                !activePlugin.activePump.isInitialized() -> RecordOnly(reason = null)
                refusal != null                          -> RecordOnly(refusal)
                else                                     -> null
            }
        )
    }
}
