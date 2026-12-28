package app.aaps.plus.closedloop

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.getPassedDurationToTimeInMinutes
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.time.SystemTimeZone
import app.aaps.core.interfaces.InterfacesStrings
import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.Predictions
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.Constraint
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.constraints.PluginConstraints
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAPSCalculationFinished
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.interfaces.utils.MidnightTime
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.extensions.convertedToAbsolute
import app.aaps.core.objects.extensions.target
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.icons.IcPluginOpenAPS
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.events.EventOpenAPSUpdateGui
import app.aaps.plugins.aps.openAPSSMB.GlucoseStatusCalculatorSMB
import app.aaps.plus.closedloop.compose.HovorkaMpcComposeContent
import app.aaps.plus.closedloop.core.HovorkaControllerConfig
import app.aaps.plus.closedloop.core.HovorkaCycleRequest
import app.aaps.plus.closedloop.core.HovorkaCycleResult
import app.aaps.plus.closedloop.core.HovorkaMpcController
import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.estimator.EstimatorMeasurement
import app.aaps.plus.closedloop.core.model.HovorkaParameters
import app.aaps.plus.closedloop.core.model.HovorkaPersonalization
import app.aaps.plus.closedloop.core.model.InsulinFormulation
import app.aaps.plus.closedloop.core.model.SubjectPersonalizationInput
import app.aaps.plus.closedloop.core.mpc.ActuationCommand
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import app.aaps.plus.closedloop.core.safety.SetFailureStatus
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import dev.zacsweers.metro.IntKey as MetroIntKey

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@MetroIntKey(235)
@SingleIn(AppScope::class)
@Inject
class HovorkaMpcPlugin(
    aapsLogger: AAPSLogger,
    override val rh: TextResolver,
    preferences: Preferences,
    notificationManager: NotificationManager,
    private val config: Config,
    private val hardLimits: HardLimits,
    private val glucoseStatusCalculator: GlucoseStatusCalculatorSMB,
    private val constraintsChecker: ConstraintsChecker,
    private val profileFunction: ProfileFunction,
    private val activePlugin: ActivePlugin,
    private val iobCobCalculator: IobCobCalculator,
    private val dateUtil: DateUtil,
    private val processedTbrEbData: ProcessedTbrEbData,
    private val persistenceLayer: PersistenceLayer,
    private val bgQualityCheck: BgQualityCheck,
    private val rxBus: RxBus,
    private val apsResultProvider: () -> APSResult,
    private val ch: ConcentrationHelper,
    private val historyReader: AapsHistoryReader
) : PluginBaseWithPreferences(
    pluginDescription = PluginDescription()
        .mainType(PluginType.APS)
        .composeContent { plugin ->
            HovorkaMpcComposeContent(
                host = plugin as HovorkaMpcControlSurface,
                dateUtil = dateUtil,
                aapsLogger = aapsLogger
            )
        }
        .icon(IcPluginOpenAPS)
        .pluginName(TextRef.AndroidRes(R.string.closedloop_hovorka_mpc))
        .description(TextRef.AndroidRes(R.string.closedloop_hovorka_mpc_description))
        .preferencesVisibleInSimpleMode(false)
        .showInList { config.APS }
        .enforce(EnforcedState.Disabled) { !(config.isEngineeringMode() && config.isDev()) },
    ownPreferences = ClosedLoopDoubleKey.entries + ClosedLoopBooleanKey.entries,
    aapsLogger, rh, preferences, notificationManager
), APS, PluginConstraints, HovorkaMpcControlSurface {

    private val controllerConfig = HovorkaControllerConfig()
    private val controller = HovorkaMpcController(controllerConfig)
    private val cycleMutex = Mutex()
    private var lastProcessedGlucoseDateMs: Long = Long.MIN_VALUE
    private var lastPumpIdentity: Pair<PumpType?, String?>? = null

    private val _uiState = MutableStateFlow(HovorkaMpcUiState())
    override val uiState: StateFlow<HovorkaMpcUiState> = _uiState.asStateFlow()

    override val algorithm = APSResult.Algorithm.HOVORKA_MPC
    override var lastAPSResult: APSResult? = null
    override var lastAPSRun: Long = 0

    override suspend fun onStop() {
        withContext(NonCancellable + Dispatchers.Default) {
            cycleMutex.withLock {
                lastAPSResult = null
                lastPumpIdentity = null
                resetControllerLocked()
            }
        }
    }

    override suspend fun invoke(initiator: String, tempBasalFallback: Boolean) = withContext(Dispatchers.Default) {
        cycleMutex.withLock {
            // Clear prior result before any early return so LoopPlugin never re-enacts a stale decision.
            lastAPSResult = null
            aapsLogger.debug(LTag.APS, "HovorkaMpc invoke from $initiator tempBasalFallback=$tempBasalFallback")

            val profile = profileFunction.getProfile()
            if (profile == null) {
                abortCycle(rh.gs(CoreUiStrings.no_profile_set))
                return@withLock
            }
            if (!isEnabled()) {
                abortCycle(rh.gs(ApsStrings.openapsma_disabled))
                return@withLock
            }

            val glucoseStatus = getGlucoseStatusData(allowOldData = false) as? GlucoseStatusSMB
            if (glucoseStatus == null) {
                abortCycle(rh.gs(ApsStrings.openapsma_no_glucose_data))
                return@withLock
            }

            val now = dateUtil.now()
            val readingAgeMs = now - glucoseStatus.date
            if (glucoseStatus.date <= 0L ||
                readingAgeMs > PROVIDER_STALE_CUTOFF_MS ||
                glucoseStatus.date > now + controllerConfig.safety.maxFutureSkewMs
            ) {
                abortCycle("Stale or future-dated CGM reading")
                return@withLock
            }

            val pump = activePlugin.activePump
            val currentPumpIdentity = runCatching { pump.model() to pump.serialNumber() }.getOrNull()
            if (lastPumpIdentity != null && currentPumpIdentity != lastPumpIdentity) {
                aapsLogger.info(LTag.APS, "HovorkaMpc resetting controller after pump change $lastPumpIdentity -> $currentPumpIdentity")
                resetControllerLocked()
            }
            lastPumpIdentity = currentPumpIdentity

            val pumpBaseBasalUph = ch.fromPump(pump.baseBasalRate)
            val isfMgdl = profile.getIsfMgdl("HovorkaMpcPlugin")
            val carbRatio = profile.getIc()
            val maxDailyBasal = profile.getMaxDailyBasal()
            val secondsFromMidnight = MidnightTime.secondsFromMidnight(now, SystemTimeZone.current())
            val icAtNow = profile.getIcTimeFromMidnight(secondsFromMidnight)

            if (!pumpBaseBasalUph.isFinite() || !isfMgdl.isFinite() || !carbRatio.isFinite() ||
                !maxDailyBasal.isFinite() || !icAtNow.isFinite() || !profile.iCfg.dia.isFinite()
            ) {
                abortCycle("Rejected non-finite profile or pump base basal")
                return@withLock
            }

            if (!hardLimits.checkHardLimits(profile.iCfg.dia, InterfacesStrings.profile_dia, hardLimits.diaRange()) ||
                !hardLimits.checkHardLimits(icAtNow, InterfacesStrings.profile_carbs_ratio_value, hardLimits.icRange()) ||
                !hardLimits.checkHardLimits(isfMgdl, InterfacesStrings.profile_sensitivity_value, HardLimits.LIMIT_ISF) ||
                !hardLimits.checkHardLimits(maxDailyBasal, CoreUiStrings.profile_max_daily_basal_value, 0.02, hardLimits.maxBasal()) ||
                !hardLimits.checkHardLimits(pumpBaseBasalUph, CoreUiStrings.current_basal_value, 0.01, hardLimits.maxBasal())
            ) {
                abortCycle("Profile or pump base basal failed hard limits")
                return@withLock
            }

            val rawTargetLow = profile.getTargetLowMgdl()
            val rawTargetHigh = profile.getTargetHighMgdl()
            val rawTargetMid = profile.getTargetMgdl()
            if (!rawTargetLow.isFinite() || !rawTargetHigh.isFinite() || !rawTargetMid.isFinite() ||
                rawTargetLow <= 0.0 || rawTargetHigh <= 0.0 || rawTargetMid <= 0.0
            ) {
                abortCycle("Rejected non-finite profile targets")
                return@withLock
            }

            var minBg = hardLimits.verifyHardLimits(Round.roundTo(rawTargetLow, 0.1), InterfacesStrings.profile_low_target, HardLimits.LIMIT_MIN_BG)
            var maxBg = hardLimits.verifyHardLimits(Round.roundTo(rawTargetHigh, 0.1), InterfacesStrings.profile_high_target, HardLimits.LIMIT_MAX_BG)
            var targetBg = hardLimits.verifyHardLimits(rawTargetMid, CoreUiStrings.temp_target_value, HardLimits.LIMIT_TARGET_BG)
            persistenceLayer.getTemporaryTargetActiveAt(now)?.let { tempTarget ->
                val ttLow = tempTarget.lowTarget
                val ttHigh = tempTarget.highTarget
                val ttMid = tempTarget.target()
                if (!ttLow.isFinite() || !ttHigh.isFinite() || !ttMid.isFinite() ||
                    ttLow <= 0.0 || ttHigh <= 0.0 || ttMid <= 0.0
                ) {
                    abortCycle("Rejected non-finite temporary target")
                    return@withLock
                }
                minBg = hardLimits.verifyHardLimits(ttLow, CoreUiStrings.temp_target_low_target, HardLimits.LIMIT_TEMP_MIN_BG)
                maxBg = hardLimits.verifyHardLimits(ttHigh, CoreUiStrings.temp_target_high_target, HardLimits.LIMIT_TEMP_MAX_BG)
                targetBg = hardLimits.verifyHardLimits(ttMid, CoreUiStrings.temp_target_value, HardLimits.LIMIT_TEMP_TARGET_BG)
            }
            if (maxBg < minBg) maxBg = minBg

            val tb = processedTbrEbData.getTempBasalIncludingConvertedExtended(now)
            val remainingTempMinutes = tb?.let { max(0, ((it.end - now + 30_000L) / 60_000L).toInt()) } ?: 0
            val currentTemp = CurrentTemp(
                duration = remainingTempMinutes,
                rate = tb?.convertedToAbsolute(now, profile) ?: 0.0,
                minutesrunning = tb?.getPassedDurationToTimeInMinutes(now)
            )
            if (!currentTemp.rate.isFinite() || currentTemp.rate < 0.0) {
                abortCycle("Rejected invalid current temp basal rate")
                return@withLock
            }

            val iobTotal = iobCobCalculator.calculateFromTreatmentsAndTemps(now, profile)
            val mealData = iobCobCalculator.getMealDataWithWaitingForCalculationFinish()
            if (!iobTotal.iob.isFinite() || !iobTotal.activity.isFinite() ||
                !mealData.carbs.isFinite() || !mealData.mealCOB.isFinite()
            ) {
                abortCycle("Rejected non-finite IOB or meal data")
                return@withLock
            }

            val prefMaxIob = preferences.get(DoubleKey.ApsSmbMaxIob)
            val prefMaxBasal = preferences.get(DoubleKey.ApsMaxBasal)
            val prefMaxBolus = preferences.get(DoubleKey.SafetyMaxBolus)
            if (!prefMaxIob.isFinite() || prefMaxIob < 0.0 ||
                !prefMaxBasal.isFinite() || prefMaxBasal <= 0.0 ||
                !prefMaxBolus.isFinite() || prefMaxBolus < 0.0
            ) {
                abortCycle("Rejected non-finite or invalid safety preferences")
                return@withLock
            }

            val inputConstraints = ConstraintObject(0.0, aapsLogger)
            val rawMaxIob = constraintsChecker.getMaxIOBAllowed().also { inputConstraints.copyReasons(it) }.value()
            val rawMaxBasal = constraintsChecker.getMaxBasalAllowed(profile).also { inputConstraints.copyReasons(it) }.value()
            val smbAllowed = constraintsChecker.isSMBModeEnabled(ConstraintObject(!tempBasalFallback, aapsLogger))
                .also { inputConstraints.copyReasons(it) }
                .value()
            val rawMaxBolus = constraintsChecker.applyBolusConstraints(ConstraintObject(prefMaxBolus, aapsLogger))
                .also { inputConstraints.copyReasons(it) }
                .value()

            val maxDailyMultiplier = preferences.get(DoubleKey.ApsMaxDailyMultiplier)
            val maxCurrentBasalMultiplier = preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)
            val smbIntervalMinutes = preferences.get(IntKey.ApsMaxSmbFrequency)
            val maxSmbBasalMinutes = preferences.get(IntKey.ApsMaxMinutesOfBasalToLimitSmb)
                .takeIf { it > 0 } ?: DEFAULT_MAX_SMB_BASAL_MINUTES
            val pumpDesc = pump.pumpDescription
            val basalStepUph = pumpDesc.tempAbsoluteStep
            val bolusStepUnits = pumpDesc.bolusStep

            if (!rawMaxIob.isFinite() || rawMaxIob >= Double.MAX_VALUE ||
                !rawMaxBasal.isFinite() || rawMaxBasal < 0.0 || rawMaxBasal >= Double.MAX_VALUE ||
                !rawMaxBolus.isFinite() || rawMaxBolus < 0.0 || rawMaxBolus >= Double.MAX_VALUE ||
                !maxDailyMultiplier.isFinite() || maxDailyMultiplier <= 0.0 ||
                !maxCurrentBasalMultiplier.isFinite() || maxCurrentBasalMultiplier <= 0.0 ||
                !basalStepUph.isFinite() || basalStepUph < 0.0 ||
                !bolusStepUnits.isFinite() || bolusStepUnits < 0.0
            ) {
                abortCycle("Rejected non-finite, unconstrained, or invalid constraint limits")
                return@withLock
            }

            val maxIob = min(rawMaxIob, hardLimits.maxIobSMB())
            val maxBasal = min(rawMaxBasal, hardLimits.maxBasal())
            val maxBolus = min(rawMaxBolus, hardLimits.maxBolus())

            val rawBodyWeight = preferences.get(ClosedLoopDoubleKey.BodyWeight)
            val rawTdd = preferences.get(ClosedLoopDoubleKey.TotalDailyDose)
            if (!rawBodyWeight.isFinite() || rawBodyWeight <= 0.0 || !rawTdd.isFinite() || rawTdd < 0.0) {
                abortCycle("Rejected non-finite personalization preferences")
                return@withLock
            }
            val bodyWeightKg = rawBodyWeight.coerceIn(HovorkaParameters.MIN_BW_KG, HovorkaParameters.MAX_BW_KG)
            val configuredTdd = if (rawTdd > 0.0) {
                rawTdd
            } else {
                HovorkaPersonalization.boundTdd(0.0, pumpBaseBasalUph, carbRatio, isfMgdl).first
            }

            val iCfg = profile.iCfg
            val formulation = InsulinFormulation(
                peakMinutes = if (iCfg.isUsable && iCfg.peak > 0) iCfg.peak else DEFAULT_PEAK_MINUTES,
                diaHours = if (iCfg.isUsable && iCfg.dia.isFinite() && iCfg.dia > 0.0) iCfg.dia else DEFAULT_DIA_HOURS,
                concentration = if (iCfg.concentration.isFinite() && iCfg.concentration > 0.0) iCfg.concentration else 1.0
            )

            val unannouncedMeals = preferences.get(ClosedLoopBooleanKey.UnannouncedMeals)
            val historySnapshot = historyReader.read(
                nowMs = now,
                profile = profile,
                lookbackMinutes = controllerConfig.estimator.historyLookbackMinutes,
                includeAnnouncedCarbs = !unannouncedMeals
            )
            val lastBolusTimeMs = max(historySnapshot.lastBolusTimeMs, iobTotal.lastBolusTime)
            val isNewReading = glucoseStatus.date != lastProcessedGlucoseDateMs
            val flatBGsDetected = bgQualityCheck.state == BgQualityCheck.State.FLAT

            val constraints = MpcConstraints(
                scheduledBasalUph = pumpBaseBasalUph,
                maxBasalUph = maxBasal,
                maxDailyBasalUph = maxDailyBasal,
                maxDailySafetyMultiplier = maxDailyMultiplier,
                currentBasalSafetyMultiplier = maxCurrentBasalMultiplier,
                maxBolusUnits = maxBolus,
                maxIobUnits = maxIob,
                currentAppIobUnits = iobTotal.iob,
                basalStepUph = basalStepUph,
                bolusStepUnits = bolusStepUnits,
                smbAllowed = smbAllowed && !tempBasalFallback,
                tempBasalFallback = tempBasalFallback,
                smbIntervalMinutes = smbIntervalMinutes,
                lastBolusTimeMs = lastBolusTimeMs,
                maxSmbBasalMinutes = maxSmbBasalMinutes,
                currentTempRateUph = currentTemp.rate,
                currentTempRemainingMinutes = currentTemp.duration
            )

            val request = HovorkaCycleRequest(
                nowMs = now,
                personalization = SubjectPersonalizationInput(
                    bodyWeightKg = bodyWeightKg,
                    configuredTddUnits = configuredTdd,
                    scheduledBasalUph = pumpBaseBasalUph,
                    isfMgdlPerU = isfMgdl,
                    carbRatioGPerU = carbRatio,
                    targetGlucoseMgdl = targetBg,
                    insulinFormulation = formulation
                ),
                measurement = EstimatorMeasurement(
                    timeMs = now,
                    glucoseMgdl = glucoseStatus.glucose,
                    isNewReading = isNewReading,
                    gapActive = false,
                    flatBGsDetected = flatBGsDetected,
                    readingTimeMs = glucoseStatus.date,
                    deltaMgdlPer5Min = glucoseStatus.delta,
                    shortAvgDeltaMgdlPer5Min = glucoseStatus.shortAvgDelta
                ),
                insulinHistory = historySnapshot.insulinHistory,
                announcedCarbs = historySnapshot.announcedCarbs,
                targetMinMgdl = minBg,
                targetMaxMgdl = maxBg,
                constraints = constraints,
                unknownPriorHistory = historySnapshot.unknownPriorHistory,
                appIobActivityUPerMin = iobTotal.activity
            )

            val cycleResult = controller.step(request)
            lastProcessedGlucoseDateMs = glucoseStatus.date

            val cmd = cycleResult.command
            val validationFailure = validateCommand(
                cmd = cmd,
                constraints = constraints,
                tempBasalFallback = tempBasalFallback
            )
            if (validationFailure != null) {
                aapsLogger.error(LTag.APS, "HovorkaMpc rejected command: $validationFailure")
                updateUiState(now, cycleResult, constraints, statusMessage = validationFailure)
                rxBus.send(EventOpenAPSUpdateGui())
                return@withLock
            }

            val predictedBgs = buildPredictions(glucoseStatus.glucose, cycleResult)
            val conciseReason = buildReason(cmd, cycleResult)
            val diagnostics = if (preferences.get(ClosedLoopBooleanKey.Diagnostics)) {
                buildDiagnostics(now, glucoseStatus, constraints, cycleResult)
            } else {
                null
            }

            // Leave variable_sens = null so IsfForCarbs falls back cleanly to profile ISF.
            val rt = RT(
                algorithm = APSResult.Algorithm.HOVORKA_MPC,
                runningDynamicIsf = false,
                timestamp = now,
                deliverAt = now,
                bg = glucoseStatus.glucose,
                eventualBG = cmd.eventualBgMgdl,
                targetBG = cmd.targetBgMgdl ?: targetBg,
                rate = cmd.rateUph,
                duration = cmd.durationMinutes,
                units = cmd.bolusUnits?.takeIf { it > 0.0 },
                insulinReq = cmd.insulinReqUnits,
                IOB = iobTotal.iob,
                COB = mealData.mealCOB,
                variable_sens = null,
                predBGs = predictedBgs,
                reason = StringBuilder(conciseReason),
                consoleError = diagnostics
            )

            val apsResult = apsResultProvider().with(rt).also {
                it.date = now
                it.inputConstraints = inputConstraints
                it.glucoseStatus = glucoseStatus
                it.currentTemp = currentTemp
                it.iobData = arrayOf(iobTotal)
                it.mealData = mealData
            }

            lastAPSResult = apsResult
            lastAPSRun = now
            updateUiState(now, cycleResult, constraints, statusMessage = null)
            aapsLogger.debug(LTag.APS, "HovorkaMpc result: $conciseReason")
            rxBus.send(EventAPSCalculationFinished())
            rxBus.send(EventOpenAPSUpdateGui())
        }
    }

    override suspend fun markInfusionSetChanged() {
        // NonCancellable ensures a user-initiated site reset completes even if the Compose screen leaves composition.
        withContext(NonCancellable + Dispatchers.Default) {
            cycleMutex.withLock {
                controller.onInfusionSetChanged()
                val setStatus = controller.currentSetFailureStatus()
                _uiState.update { current ->
                    current.copy(setFailure = setStatus.toUiState())
                }
                aapsLogger.info(LTag.APS, "HovorkaMpc infusion set marked changed")
            }
        }
    }

    suspend fun onControllerRestart() {
        withContext(NonCancellable + Dispatchers.Default) {
            cycleMutex.withLock {
                resetControllerLocked()
            }
        }
    }

    private fun resetControllerLocked() {
        controller.onRestart()
        lastProcessedGlucoseDateMs = Long.MIN_VALUE
        _uiState.update { current ->
            current.copy(setFailure = controller.currentSetFailureStatus().toUiState())
        }
    }

    override fun getGlucoseStatusData(allowOldData: Boolean): GlucoseStatus? {
        val raw = try {
            glucoseStatusCalculator.getGlucoseStatusData(allowOldData)
        } catch (e: IllegalArgumentException) {
            aapsLogger.error(LTag.APS, "Rejected non-finite glucose status: ${e.message}")
            return null
        } ?: return null

        if (!raw.glucose.isFinite() || raw.glucose <= 0.0 ||
            !raw.delta.isFinite() || !raw.shortAvgDelta.isFinite() ||
            !raw.longAvgDelta.isFinite() || !raw.noise.isFinite()
        ) {
            aapsLogger.error(LTag.APS, "Rejected invalid glucose status: $raw")
            return null
        }
        return raw
    }

    override fun isSuperBolusEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        value.set(false)
        return value
    }

    override suspend fun isSMBModeEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        if (!preferences.get(BooleanKey.ApsUseSmb)) value.set(false, rh.gs(ApsStrings.smb_disabled_in_preferences), this)
        return value
    }

    override suspend fun applyMaxIOBConstraints(maxIob: Constraint<Double>): Constraint<Double> {
        if (isEnabled()) {
            val fromPreferences = preferences.get(DoubleKey.ApsSmbMaxIob)
            val hardLimit = hardLimits.maxIobSMB()
            if (!fromPreferences.isFinite() || fromPreferences < 0.0 || !hardLimit.isFinite() || hardLimit < 0.0) {
                maxIob.set(0.0, "Non-finite or invalid max IOB limit", this)
                return maxIob
            }
            maxIob.setIfSmaller(fromPreferences, rh.gs(ApsStrings.limiting_iob, fromPreferences, rh.gs(ApsStrings.maxvalueinpreferences)), this)
            maxIob.setIfSmaller(hardLimit, rh.gs(ApsStrings.limiting_iob, hardLimit, rh.gs(ApsStrings.hardlimit)), this)
        }
        return maxIob
    }

    override fun applyBasalConstraints(absoluteRate: Constraint<Double>, profile: Profile): Constraint<Double> {
        if (isEnabled()) {
            val prefMaxBasal = preferences.get(DoubleKey.ApsMaxBasal)
            val prefBasalMult = preferences.get(DoubleKey.ApsMaxCurrentBasalMultiplier)
            val prefDailyMult = preferences.get(DoubleKey.ApsMaxDailyMultiplier)
            val currentBasal = profile.getBasal()
            val maxDailyBasal = profile.getMaxDailyBasal()
            if (!prefMaxBasal.isFinite() || prefMaxBasal <= 0.0 ||
                !prefBasalMult.isFinite() || prefBasalMult <= 0.0 ||
                !prefDailyMult.isFinite() || prefDailyMult <= 0.0 ||
                !currentBasal.isFinite() || currentBasal < 0.0 ||
                !maxDailyBasal.isFinite() || maxDailyBasal < 0.0
            ) {
                absoluteRate.set(0.0, "Non-finite or invalid basal constraint limit", this)
                return absoluteRate
            }
            var maxBasal = prefMaxBasal
            if (maxBasal < maxDailyBasal) {
                maxBasal = maxDailyBasal
                absoluteRate.addReason(rh.gs(ApsStrings.increasing_max_basal), this)
            }
            limitRate(absoluteRate, maxBasal, ApsStrings.maxvalueinpreferences)
            limitRate(absoluteRate, twoDecimalsDown(prefBasalMult * currentBasal), ApsStrings.max_basal_multiplier)
            limitRate(absoluteRate, twoDecimalsDown(prefDailyMult * maxDailyBasal), ApsStrings.max_daily_basal_multiplier)
        }
        return absoluteRate
    }

    private fun limitRate(rate: Constraint<Double>, limit: Double, reason: TextRef) {
        rate.setIfSmaller(limit, rh.gs(CoreUiStrings.limitingbasalratio, limit, rh.gs(reason)), this)
    }

    private fun twoDecimalsDown(value: Double): Double = floor(value * 100) / 100

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "closedloop_settings",
        titleResId = R.string.closedloop_hovorka_mpc,
        items = listOf(
            ClosedLoopDoubleKey.BodyWeight,
            ClosedLoopDoubleKey.TotalDailyDose,
            ClosedLoopBooleanKey.UnannouncedMeals,
            DoubleKey.ApsMaxBasal,
            DoubleKey.ApsSmbMaxIob,
            BooleanKey.ApsUseSmb,
            IntKey.ApsMaxSmbFrequency,
            PreferenceSubScreenDef(
                key = "closedloop_advanced",
                title = CoreUiStrings.advanced_settings_title,
                items = listOf(
                    IntKey.ApsMaxMinutesOfBasalToLimitSmb,
                    DoubleKey.ApsMaxDailyMultiplier,
                    DoubleKey.ApsMaxCurrentBasalMultiplier,
                    ClosedLoopBooleanKey.Diagnostics
                )
            )
        ),
        icon = pluginDescription.icon
    )

    private fun abortCycle(reason: String) {
        aapsLogger.debug(LTag.APS, "HovorkaMpc aborted: $reason")
        _uiState.update { current ->
            current.copy(
                statusMessage = reason,
                glucoseUnit = currentGlucoseUnit(),
                setFailure = controller.currentSetFailureStatus().toUiState()
            )
        }
        rxBus.send(EventOpenAPSUpdateGui())
    }

    internal fun validateCommand(
        cmd: ActuationCommand,
        constraints: MpcConstraints,
        tempBasalFallback: Boolean
    ): String? {
        if (!cmd.valid) return cmd.reason.ifBlank { "Controller returned invalid command" }
        val rate = cmd.rateUph
        val duration = cmd.durationMinutes
        val bolus = cmd.bolusUnits
        if ((rate == null) != (duration == null)) return "Mismatched rate/duration pair"
        if (rate != null && (!rate.isFinite() || rate < 0.0)) return "Non-finite or negative TBR rate"
        if (duration != null && duration < 0) return "Negative TBR duration"
        if (rate != null && rate > 0.0 && (duration ?: 0) <= 0) return "Non-zero TBR with non-positive duration"
        if (bolus != null && (!bolus.isFinite() || bolus < 0.0)) return "Non-finite or negative SMB"
        val eventualBg = cmd.eventualBgMgdl
        if (eventualBg == null || !eventualBg.isFinite()) return "Missing or non-finite eventualBG"
        val targetBg = cmd.targetBgMgdl
        if (targetBg != null && !targetBg.isFinite()) return "Non-finite targetBG"
        val insulinReq = cmd.insulinReqUnits
        if (insulinReq != null && !insulinReq.isFinite()) return "Non-finite insulinReq"

        val smbUnits = bolus ?: 0.0
        if (tempBasalFallback && smbUnits > 0.0) return "SMB emitted during tempBasalFallback"
        if (!constraints.smbAllowed && smbUnits > 0.0) return "SMB emitted while disallowed"
        if (smbUnits > constraints.maxBolusUnits + TOLERANCE) return "SMB exceeds maxBolus"
        if (rate != null && rate > constraints.maxBasalUph + TOLERANCE) return "TBR exceeds maxBasal"

        if (constraints.maxIobUnits <= 0.0) {
            if (smbUnits > 0.0) return "SMB emitted in LGS mode"
            if (rate != null && rate > constraints.scheduledBasalUph + TOLERANCE) return "Above-basal TBR in LGS mode"
        } else {
            val positiveTbrDev = if (rate != null && duration != null && duration > 0) {
                max(0.0, (rate - constraints.scheduledBasalUph) * (duration / 60.0))
            } else {
                0.0
            }
            val remainingCapacity = max(0.0, constraints.maxIobUnits - constraints.currentAppIobUnits)
            if (positiveTbrDev + smbUnits > remainingCapacity + TOLERANCE) {
                return "Post-quantisation joint TBR+SMB exposure exceeded maxIOB"
            }
        }
        return null
    }

    private fun buildPredictions(currentGlucoseMgdl: Double, result: HovorkaCycleResult): Predictions? {
        val predMmol = result.solveResult?.predictedPlasmaMmol ?: return null
        if (predMmol.isEmpty()) return null
        val points = ArrayList<Int>(predMmol.size + 1)
        points.add(currentGlucoseMgdl.roundToInt().coerceIn(PRED_MIN_BG, PRED_MAX_BG))
        for (mmol in predMmol) {
            if (!mmol.isFinite()) return null
            points.add(HovorkaUnits.mmolToMgdl(mmol).roundToInt().coerceIn(PRED_MIN_BG, PRED_MAX_BG))
        }
        return Predictions(IOB = points)
    }

    private fun buildReason(cmd: ActuationCommand, result: HovorkaCycleResult): String = buildString {
        val tbrText = if (cmd.rateUph != null && cmd.durationMinutes != null) {
            String.format(Locale.US, "TBR %.2fU/h %dm", cmd.rateUph, cmd.durationMinutes)
        } else {
            "TBR unchanged"
        }
        append(tbrText)
        val smb = cmd.bolusUnits ?: 0.0
        if (smb > 0.0) {
            append(String.format(Locale.US, ", SMB %.2fU", smb))
        }
        if (cmd.limitingFactor.isNotBlank()) {
            append(" [").append(cmd.limitingFactor).append("]")
        }
        val uamPhase = result.uamStatus?.phase
        if (uamPhase != null && uamPhase.name != "INACTIVE") {
            append(" UAM=").append(uamPhase.name)
        }
        val setState = result.setFailureStatus?.state
        if (setState != null && setState.name != "OK") {
            append(" Set=").append(setState.name)
        }
        if (cmd.reason.isNotBlank()) {
            append(": ").append(cmd.reason)
        }
    }

    private fun buildDiagnostics(
        nowMs: Long,
        glucoseStatus: GlucoseStatusSMB,
        constraints: MpcConstraints,
        result: HovorkaCycleResult
    ): MutableList<String> {
        val lines = mutableListOf<String>()
        lines += String.format(
            Locale.US,
            "t=%d bg=%.1f delta=%.2f iob=%.2f maxIob=%.2f basal=%.2f maxBasal=%.2f smbAllowed=%s fallback=%s",
            nowMs, glucoseStatus.glucose, glucoseStatus.delta, constraints.currentAppIobUnits,
            constraints.maxIobUnits, constraints.scheduledBasalUph, constraints.maxBasalUph,
            constraints.smbAllowed, constraints.tempBasalFallback
        )
        result.estimatorSnapshot?.let { snap ->
            val estBg = HovorkaUnits.mmolToMgdl(snap.state.plasmaGlucoseMmol(snap.adaptedParameters))
            lines += String.format(
                Locale.US,
                "ekf estBg=%.1f fc=%.4f pSens=%.2f pAg=%.2f cov=%.0fm rebuilt=%s",
                estBg, snap.glucoseFluxCorrectionMmolPerMin, snap.deviates.pSens, snap.deviates.pAg,
                snap.historyCoverageMinutes, snap.rebuiltHistory
            )
        }
        result.solveResult?.let { solve ->
            lines += String.format(
                Locale.US,
                "mpc iter=%d elapsed=%.1fms converged=%s fallback=%s minBg=%.1f finalBg=%.1f",
                solve.iterations, solve.elapsedMs, solve.converged, solve.usedFallback,
                HovorkaUnits.mmolToMgdl(solve.minPredictedPlasmaMmol),
                HovorkaUnits.mmolToMgdl(solve.finalPredictedPlasmaMmol)
            )
        }
        result.uamStatus?.let { uam ->
            lines += String.format(
                Locale.US,
                "uam phase=%s conf=%.2f roc=%.3f projFc=%.4f",
                uam.phase.name, uam.confidence, uam.measuredRocMmolPer5Min, uam.projectedUamFluxMmolPerMin
            )
        }
        result.safetyResult?.let { safety ->
            lines += "safety overridden=${safety.overridden} violations=${safety.violations.joinToString { it.name }}"
        }
        result.setFailureStatus?.let { sf ->
            lines += String.format(
                Locale.US,
                "setFailure state=%s unabsorbed=%.2fU episode=%.0fm reason=%s",
                sf.state.name, sf.cumulativeUnabsorbedUnits, sf.episodeMinutes, sf.reason
            )
        }
        return lines
    }

    private fun updateUiState(
        nowMs: Long,
        result: HovorkaCycleResult,
        constraints: MpcConstraints,
        statusMessage: String?
    ) {
        val cmd = result.command
        val snap = result.estimatorSnapshot
        val uam = result.uamStatus
        val safety = result.safetyResult
        val setStatus = result.setFailureStatus ?: controller.currentSetFailureStatus()

        _uiState.value = HovorkaMpcUiState(
            statusMessage = statusMessage,
            lastRunTimeMs = nowMs,
            glucoseUnit = currentGlucoseUnit(),
            decision = HovorkaMpcUiState.DecisionState(
                rateUph = cmd.rateUph,
                durationMinutes = cmd.durationMinutes,
                smbUnits = cmd.bolusUnits,
                eventualBgMgdl = cmd.eventualBgMgdl,
                targetBgMgdl = cmd.targetBgMgdl,
                limitingFactor = cmd.limitingFactor,
                reason = cmd.reason,
                solverElapsedMs = result.solveResult?.elapsedMs,
                solverUsedFallback = result.solveResult?.usedFallback ?: false
            ),
            estimator = if (snap != null && uam != null) {
                HovorkaMpcUiState.EstimatorState(
                    estimatedPlasmaBgMgdl = HovorkaUnits.mmolToMgdl(snap.state.plasmaGlucoseMmol(snap.adaptedParameters)),
                    fluxCorrectionMmolPerMin = snap.glucoseFluxCorrectionMmolPerMin,
                    uamPhase = uam.phase,
                    uamConfidence = uam.confidence,
                    pSens = snap.deviates.pSens,
                    pAg = snap.deviates.pAg
                )
            } else {
                null
            },
            safety = HovorkaMpcUiState.SafetyState(
                overridden = safety?.overridden ?: false,
                violations = safety?.violations?.map { it.name } ?: emptyList(),
                maxIobUnits = constraints.maxIobUnits,
                lgsActive = constraints.maxIobUnits <= 0.0,
                smbAllowed = constraints.smbAllowed,
                tempBasalFallback = constraints.tempBasalFallback
            ),
            setFailure = setStatus.toUiState()
        )
    }

    private fun currentGlucoseUnit(): GlucoseUnit =
        runCatching { profileFunction.getUnits() }.getOrNull() ?: GlucoseUnit.MGDL

    private fun SetFailureStatus.toUiState() = HovorkaMpcUiState.SetFailureUiState(
        state = state,
        cumulativeUnabsorbedUnits = cumulativeUnabsorbedUnits,
        reason = reason
    )

    companion object {

        private const val PROVIDER_STALE_CUTOFF_MS = 7 * 60_000L
        private const val DEFAULT_PEAK_MINUTES = 55
        private const val DEFAULT_DIA_HOURS = 5.0
        private const val DEFAULT_MAX_SMB_BASAL_MINUTES = 30
        private const val PRED_MIN_BG = 39
        private const val PRED_MAX_BG = 500
        private const val TOLERANCE = 1e-6
    }
}
