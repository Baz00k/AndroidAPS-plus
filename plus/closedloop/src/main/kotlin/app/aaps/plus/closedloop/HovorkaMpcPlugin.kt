package app.aaps.plus.closedloop

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.aps.APS
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.Predictions
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.SmbSwitch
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
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.withNote
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.icons.IcPluginOpenAPS
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.events.EventOpenAPSUpdateGui
import app.aaps.plugins.aps.openAPSSMB.GlucoseStatusCalculatorSMB
import app.aaps.plus.closedloop.compose.HovorkaMpcComposeContent
import app.aaps.plus.closedloop.core.HovorkaControllerConfig
import app.aaps.plus.closedloop.core.HovorkaCycleResult
import app.aaps.plus.closedloop.core.HovorkaMpcController
import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.mpc.ActuationCommand
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import app.aaps.plus.closedloop.core.safety.SetFailureState
import app.aaps.plus.closedloop.core.safety.SetFailureStatus
import app.aaps.plus.closedloop.core.uam.UamPhase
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
    private val historyReader: AapsHistoryReader,
    private val smbSwitch: SmbSwitch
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
    private val cyclePreparer = HovorkaCyclePreparer(
        aapsLogger = aapsLogger,
        rh = rh,
        preferences = preferences,
        hardLimits = hardLimits,
        glucoseStatusCalculator = glucoseStatusCalculator,
        constraintsChecker = constraintsChecker,
        profileFunction = profileFunction,
        activePlugin = activePlugin,
        iobCobCalculator = iobCobCalculator,
        dateUtil = dateUtil,
        processedTbrEbData = processedTbrEbData,
        persistenceLayer = persistenceLayer,
        bgQualityCheck = bgQualityCheck,
        ch = ch,
        historyReader = historyReader,
        controllerConfig = controllerConfig,
        smbSwitch = smbSwitch
    )
    private val cycleMutex = Mutex()
    private val siteChangeTracker = SiteChangeTracker()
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

            if (profileFunction.getProfile() == null) {
                abortCycle(rh.gs(CoreUiStrings.no_profile_set))
                return@withLock
            }
            if (!isEnabled()) {
                abortCycle(rh.gs(ApsStrings.openapsma_disabled))
                return@withLock
            }

            val currentPumpIdentity = cyclePreparer.currentPumpIdentity()
            if (lastPumpIdentity != null && currentPumpIdentity != lastPumpIdentity) {
                aapsLogger.info(LTag.APS, "HovorkaMpc resetting controller after pump change $lastPumpIdentity -> $currentPumpIdentity")
                resetControllerLocked()
            }
            lastPumpIdentity = currentPumpIdentity

            val prepared = when (val prep = cyclePreparer.prepare(tempBasalFallback, lastProcessedGlucoseDateMs)) {
                is CyclePreparationResult.Aborted -> {
                    abortCycle(prep.reason)
                    return@withLock
                }
                is CyclePreparationResult.Ready -> prep.cycle
            }

            val now = prepared.nowMs
            val glucoseStatus = prepared.glucoseStatus

            val constraints = prepared.constraints
            val request = prepared.request
            val iobTotal = prepared.iobTotal
            val mealData = prepared.mealData
            val currentTemp = prepared.currentTemp
            val inputConstraints = prepared.inputConstraints
            val targetBg = prepared.targetBgMgdl

            handleSiteChangeLocked(prepared.latestSiteChangeMs, now)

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
            val conciseReason = buildReason(cmd, cycleResult) +
                (prepared.safeFallbackReason?.let { ": $it" } ?: "")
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
                // The decision this run really made, see ActuationCommand.smbAllowed. Only shown. An abort
                // publishes no result, and then LoopPlugin keeps the previous run's: the overview goes by that
                // one until it is older than its valid minutes, which is upstream's behaviour for every APS.
                smbAllowed = cmd.smbAllowed,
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

    suspend fun onControllerRestart() {
        withContext(NonCancellable + Dispatchers.Default) {
            cycleMutex.withLock {
                resetControllerLocked()
            }
        }
    }

    private fun handleSiteChangeLocked(latestSiteChangeMs: Long?, nowMs: Long) {
        if (siteChangeTracker.observe(latestSiteChangeMs, nowMs)) {
            controller.onInfusionSetChanged()
            aapsLogger.info(LTag.APS, "HovorkaMpc detected AAPS Site Change event at $latestSiteChangeMs; reset infusion set failure state")
        }
    }

    private fun resetControllerLocked() {
        controller.onRestart()
        lastProcessedGlucoseDateMs = Long.MIN_VALUE
        siteChangeTracker.reset()
        _uiState.update { current ->
            current.copy(setFailure = controller.currentSetFailureStatus().toUiState())
        }
    }

    override fun getGlucoseStatusData(allowOldData: Boolean): GlucoseStatus? =
        cyclePreparer.getValidatedGlucoseStatus(allowOldData)

    override fun isSuperBolusEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        value.set(false)
        return value
    }

    override suspend fun isSMBModeEnabled(value: Constraint<Boolean>): Constraint<Boolean> {
        // The switch in force, as OpenAPS SMB: a running scene can turn SMB off without writing the checkbox.
        val smb = smbSwitch.inForce()
        if (!smb.isOn) value.set(false, smbOffReason(smb, rh), this)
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
            // While a scene sets SMB, the setting says so: it applies again when the scene ends
            BooleanKey.ApsUseSmb.withNote { smbSceneNote(smbSwitch.inForce(), rh) },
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
    ): String? = HovorkaCyclePreparer.validateCommand(cmd, constraints, tempBasalFallback)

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

    private fun buildReason(cmd: ActuationCommand, result: HovorkaCycleResult): String {
        val rateUph = cmd.rateUph
        val durationMinutes = cmd.durationMinutes
        val base = if (rateUph != null && durationMinutes != null) {
            "TBR ${rootFixed(rateUph, 2)}U/h ${durationMinutes}m"
        } else {
            "TBR unchanged"
        }
        val smb = cmd.bolusUnits ?: 0.0
        val header = buildList {
            add(if (smb > 0.0) "$base, SMB ${rootFixed(smb, 2)}U" else base)
            if (cmd.limitingFactor.isNotBlank()) add("[${cmd.limitingFactor}]")
            val uamLabel = when (result.uamStatus?.phase) {
                UamPhase.RISING -> "Rising"
                UamPhase.PEAK_OR_FALLING -> "Peak/falling"
                else -> null
            }
            if (uamLabel != null) add("UAM=$uamLabel")
            val setLabel = when (result.setFailureStatus?.state) {
                SetFailureState.SUSPECTED -> "Suspected"
                SetFailureState.DETECTED -> "Detected"
                else -> null
            }
            if (setLabel != null) add("Set=$setLabel")
        }.joinToString(" ")
        return if (cmd.reason.isNotBlank()) "$header: ${cmd.reason}" else header
    }

    private fun buildDiagnostics(
        nowMs: Long,
        glucoseStatus: GlucoseStatusSMB,
        constraints: MpcConstraints,
        result: HovorkaCycleResult
    ): MutableList<String> = mutableListOf<String>().apply {
        add(
            "t=$nowMs bg=${rootFixed(glucoseStatus.glucose, 1)} delta=${rootFixed(glucoseStatus.delta, 2)} " +
                "iob=${rootFixed(constraints.currentAppIobUnits, 2)} maxIob=${rootFixed(constraints.maxIobUnits, 2)} " +
                "basal=${rootFixed(constraints.scheduledBasalUph, 2)} maxBasal=${rootFixed(constraints.maxBasalUph, 2)} " +
                "smbAllowed=${constraints.smbAllowed} fallback=${constraints.tempBasalFallback}"
        )
        result.estimatorSnapshot?.let { snap ->
            val estBg = HovorkaUnits.mmolToMgdl(snap.state.plasmaGlucoseMmol(snap.adaptedParameters))
            add(
                "ekf estBg=${rootFixed(estBg, 1)} fc=${rootFixed(snap.glucoseFluxCorrectionMmolPerMin, 4)} " +
                    "pSens=${rootFixed(snap.deviates.pSens, 2)} pAg=${rootFixed(snap.deviates.pAg, 2)} " +
                    "cov=${rootFixed(snap.historyCoverageMinutes, 0)}m rebuilt=${snap.rebuiltHistory}"
            )
        }
        result.solveResult?.let { solve ->
            add(
                "mpc iter=${solve.iterations} elapsed=${rootFixed(solve.elapsedMs, 1)}ms " +
                    "converged=${solve.converged} fallback=${solve.usedFallback} " +
                    "minBg=${rootFixed(HovorkaUnits.mmolToMgdl(solve.minPredictedPlasmaMmol), 1)} " +
                    "finalBg=${rootFixed(HovorkaUnits.mmolToMgdl(solve.finalPredictedPlasmaMmol), 1)}"
            )
        }
        result.uamStatus?.let { uam ->
            add(
                "uam phase=${uam.phase.name} conf=${rootFixed(uam.confidence, 2)} " +
                    "roc=${rootFixed(uam.measuredRocMmolPer5Min, 3)} projFc=${rootFixed(uam.projectedUamFluxMmolPerMin, 4)}"
            )
        }
        result.safetyResult?.let { safety ->
            add("safety overridden=${safety.overridden} violations=${safety.violations.joinToString { it.name }}")
        }
        result.setFailureStatus?.let { sf ->
            add(
                "setFailure state=${sf.state.name} unabsorbed=${rootFixed(sf.cumulativeUnabsorbedUnits, 2)}U " +
                    "episode=${rootFixed(sf.episodeMinutes, 0)}m reason=${sf.reason}"
            )
        }
    }

    private fun rootFixed(value: Double, decimals: Int): String =
        String.format(Locale.ROOT, "%.${decimals}f", value)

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
                // The same flag the result publishes, so the screen and the overview cannot disagree
                smbAllowed = cmd.smbAllowed,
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

        private const val PRED_MIN_BG = 39
        private const val PRED_MAX_BG = 500
    }
}
