package app.aaps.plus.calculator

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TT
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.profile.ProfileStore
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.extensions.round
import app.aaps.core.objects.extensions.valueToUnits
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.core.objects.runningMode.PumpCommandGate
import app.aaps.core.objects.runningMode.RunningModeGuard
import dev.zacsweers.metro.Inject

/** What was read at one look, glucose in the user's unit. Equal ones change nothing, however many records came in between. */
internal data class Facts(
    /** The newest one, however old. */
    val reading: Reading?,
    val marks: ClosedFloatingPointRange<Double>,
    /** In mg/dL in 5 minutes, null when not known. */
    val trend: Double?,
    /** In units. Upstream reads it by itself with each calculation. Here it only tells when it has changed. */
    val insulinOnBoard: Double,
    /** In grams, null when not known. */
    val carbsOnBoard: Double?,
    /** The pump's step in units. It can come late, and change with the insulin. */
    val step: Double,
    val maxBolus: Double,
    /** In grams. */
    val maxCarbs: Int,
    val hasProfile: Boolean,
    val runningProfile: String,
    val storedProfiles: List<String>,
    /** The temporary one, while it runs. */
    val target: TT?,
    val targetText: String?,
    val recordOnly: RecordOnly?
) {

    /** How many of them a dose needs. */
    val decimals: Int get() = decimalsOf(step)
    val freshReading: Reading? get() = reading?.takeUnless { it.isOld }
}

/** [ageMinutes] is null when its time lies ahead, so nobody knows how old it is. */
internal data class Reading(val value: Double, val ageMinutes: Int?) {

    val isOld: Boolean get() = ageMinutes == null || ageMinutes >= Constants.OLD_BG_MINUTES

    companion object {

        /**
         * After the clock was set back, a reading from before stays the newest however old it gets. Upstream's loop refuses it from the
         * same limit on, although `actualBg()` takes it for current.
         */
        fun at(timestamp: Long, value: Double, now: Long) =
            Reading(value, if (timestamp - now > T.mins(MOST_AHEAD_MINUTES).msecs()) null else T.msecs((now - timestamp).coerceAtLeast(0)).mins().toInt())

        private const val MOST_AHEAD_MINUTES = 5L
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
    private val constraintsChecker: ConstraintsChecker,
    private val preferences: Preferences,
    private val dateUtil: DateUtil
) {

    internal suspend fun read(): Facts {
        val now = dateUtil.now()
        val units = profileFunction.getUnits()
        val reading = iobCobCalculator.ads.lastBg()?.let { Reading.at(it.timestamp, it.valueToUnits(units), now) }
        val target = persistenceLayer.getTemporaryTargetActiveAt(now)
        val refusal = runningModeGuard.rejectionMessage(PumpCommandGate.CommandKind.BOLUS)
        val carbsOnBoard = iobCobCalculator.getCobInfo("Calculator").displayCob
        val running = profileFunction.getProfile()
        val store = profileRepository.profile.value
        return Facts(
            reading = reading,
            marks = preferences.get(UnitDoubleKey.OverviewLowMark)..preferences.get(UnitDoubleKey.OverviewHighMark),
            trend = glucoseStatusProvider.glucoseStatusData?.shortAvgDelta.takeUnless { reading != null && reading.ageMinutes == null },
            insulinOnBoard = iobCobCalculator.calculateIobFromBolus().round().iob + iobCobCalculator.calculateIobFromTempBasalsIncludingConvertedExtended().round().basaliob,
            carbsOnBoard = carbsOnBoard,
            step = activePlugin.activePump.pumpDescription.bolusStep,
            maxBolus = constraintsChecker.getMaxBolusAllowed().value(),
            maxCarbs = constraintsChecker.getMaxCarbsAllowed().value(),
            hasProfile = running != null && store != null,
            runningProfile = profileFunction.getProfileName(),
            storedProfiles = if (running == null || store == null) emptyList() else others(running, store),
            target = target,
            targetText = target?.let { profileUtil.toTargetRangeString(it.lowTarget, it.highTarget, GlucoseUnit.MGDL) },
            recordOnly = when {
                !activePlugin.activePump.isInitialized() -> RecordOnly(reason = null)
                refusal != null                          -> RecordOnly(refusal)
                else                                     -> null
            }
        )
    }

    /** One is left out only when it runs exactly as it is stored. A running one can have a percentage or be from before an edit. */
    private suspend fun others(running: EffectiveProfile, store: ProfileStore): List<String> {
        val name = profileFunction.getOriginalProfileName()
        val runsAsStored = store.getSpecificProfile(name)?.let { ProfileSealed.Pure(it, activePlugin).isEqual(running, ignoreName = true) } == true
        return store.getProfileList().map { it.toString() }.filterNot { runsAsStored && it == name }
    }
}
