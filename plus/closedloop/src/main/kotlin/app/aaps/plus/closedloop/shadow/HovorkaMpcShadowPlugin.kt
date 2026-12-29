package app.aaps.plus.closedloop.shadow

import android.content.Context
import androidx.annotation.VisibleForTesting
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.ConstraintsChecker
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
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.interfaces.rx.events.EventLoopUpdateGui
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcPluginOpenAPS
import app.aaps.database.di.DatabaseConfig
import app.aaps.plugins.aps.openAPSSMB.GlucoseStatusCalculatorSMB
import app.aaps.plus.closedloop.AapsHistoryReader
import app.aaps.plus.closedloop.CyclePreparationResult
import app.aaps.plus.closedloop.HovorkaCyclePreparer
import app.aaps.plus.closedloop.HovorkaMpcPlugin
import app.aaps.plus.closedloop.R
import app.aaps.plus.closedloop.compose.HovorkaShadowComposeContent
import app.aaps.plus.closedloop.core.HovorkaControllerConfig
import app.aaps.plus.closedloop.core.HovorkaCycleRequest
import app.aaps.plus.closedloop.core.HovorkaCycleResult
import app.aaps.plus.closedloop.core.HovorkaMpcController
import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.mpc.MpcConstraints
import app.aaps.plus.closedloop.rollback.HovorkaDatabaseRollback
import app.aaps.plus.closedloop.rollback.RollbackReport
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import dev.zacsweers.metro.IntKey as MetroIntKey

/**
 * Out-of-band shadow runner observing [EventLoopUpdateGui] under a wall-clock timeout.
 * Never queues pump commands, writes Room `apsResults`, mutates live loop state, or uploads Nightscout status.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@MetroIntKey(905)
@SingleIn(AppScope::class)
@Inject
class HovorkaMpcShadowPlugin(
    private val context: Context,
    private val databaseConfig: DatabaseConfig,
    aapsLogger: AAPSLogger,
    override val rh: TextResolver,
    private val preferences: Preferences,
    notificationManager: NotificationManager,
    private val config: Config,
    private val hardLimits: HardLimits,
    private val glucoseStatusCalculator: GlucoseStatusCalculatorSMB,
    private val constraintsChecker: ConstraintsChecker,
    private val profileFunction: ProfileFunction,
    private val activePlugin: ActivePlugin,
    private val loop: Loop,
    private val iobCobCalculator: IobCobCalculator,
    private val dateUtil: DateUtil,
    private val processedTbrEbData: ProcessedTbrEbData,
    private val persistenceLayer: PersistenceLayer,
    private val bgQualityCheck: BgQualityCheck,
    private val rxBus: RxBus,
    private val ch: ConcentrationHelper,
    private val historyReader: AapsHistoryReader
) : PluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.GENERAL)
        .composeContent { plugin ->
            HovorkaShadowComposeContent(
                host = plugin as HovorkaShadowControlSurface,
                dateUtil = dateUtil,
                aapsLogger = aapsLogger
            )
        }
        .icon(IcPluginOpenAPS)
        .pluginName(TextRef.AndroidRes(R.string.closedloop_shadow_name))
        .description(TextRef.AndroidRes(R.string.closedloop_shadow_description))
        .preferencesVisibleInSimpleMode(false)
        .showInList { config.APS }
        .enforce(EnforcedState.Disabled) { !(config.isEngineeringMode() && config.isDev()) },
    aapsLogger, rh, notificationManager
), HovorkaShadowControlSurface {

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
        controllerConfig = controllerConfig
    )
    private val cycleMutex = Mutex()
    private val lastDedupeKey = AtomicReference<Pair<Long, Long>?>(null)
    private val eventsObserved = AtomicLong(0L)

    private var shadowScope: CoroutineScope? = null
    private var guiCollectorJob: Job? = null
    @Volatile
    private var lastCycleJob: Job? = null
    private var lastProcessedGlucoseDateMs: Long = Long.MIN_VALUE
    private var lastPumpIdentity: Pair<PumpType?, String?>? = null
    private var siteChangeWatermarkInitialized: Boolean = false
    private var lastHandledSiteChangeMs: Long = Long.MIN_VALUE

    private val defaultLogStore: ShadowLogStore by lazy {
        ShadowLogStore(ShadowLogStore.defaultDir(context.filesDir))
    }
    private val defaultRollback: HovorkaDatabaseRollback by lazy {
        HovorkaDatabaseRollback()
    }

    @VisibleForTesting var shadowTimeoutMs: Long = DEFAULT_SHADOW_TIMEOUT_MS
    internal var workerDispatcher: CoroutineDispatcher = Dispatchers.Default
    @VisibleForTesting var logStoreOverride: ShadowLogStore? = null
    @VisibleForTesting var exportDirOverride: File? = null
    @VisibleForTesting var dbFileOverride: File? = null
    internal var rollbackOverride: HovorkaDatabaseRollback? = null
    internal var controllerStepOverride: (suspend (HovorkaCycleRequest) -> HovorkaCycleResult)? = null
    @VisibleForTesting var beforeStepHook: (suspend () -> Unit)? = null

    private val logStore: ShadowLogStore
        get() = logStoreOverride ?: defaultLogStore

    private val databaseRollback: HovorkaDatabaseRollback
        get() = rollbackOverride ?: defaultRollback

    private val _uiState = MutableStateFlow(HovorkaShadowUiState())
    override val uiState: StateFlow<HovorkaShadowUiState> = _uiState.asStateFlow()

    override suspend fun onStart() {
        val scope = CoroutineScope(workerDispatcher + SupervisorJob())
        guiCollectorJob?.cancel()
        shadowScope?.cancel()
        shadowScope = scope
        guiCollectorJob = rxBus
            .toFlow(EventLoopUpdateGui::class)
            .collectResilient(
                scope = scope,
                aapsLogger = aapsLogger,
                tag = LTag.APS,
                start = CoroutineStart.UNDISPATCHED
            ) {
                onLiveLoopGuiEvent()
                eventsObserved.incrementAndGet()
            }
        _uiState.update { current ->
            current.copy(
                isActive = true,
                statusMessage = rh.gs(TextRef.AndroidRes(R.string.closedloop_shadow_status_idle)),
                glucoseUnit = currentGlucoseUnit()
            )
        }
        scope.launch {
            try {
                refreshStats()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "HovorkaMpcShadow initial stats refresh failed", e)
            }
        }
    }

    override suspend fun onStop() {
        guiCollectorJob?.cancel()
        guiCollectorJob = null
        shadowScope?.cancel()
        shadowScope = null
        lastCycleJob = null
        lastDedupeKey.set(null)
        withContext(NonCancellable + workerDispatcher) {
            cycleMutex.withLock {
                controller.onRestart()
                lastProcessedGlucoseDateMs = Long.MIN_VALUE
                lastPumpIdentity = null
                siteChangeWatermarkInitialized = false
                lastHandledSiteChangeMs = Long.MIN_VALUE
                _uiState.update { current ->
                    current.copy(
                        isActive = false,
                        statusMessage = rh.gs(TextRef.AndroidRes(R.string.closedloop_shadow_status_disabled))
                    )
                }
            }
        }
    }

    override suspend fun refreshStats() = withContext(Dispatchers.IO) {
        val archiveStats = logStore.stats()
        val dbFile = resolveDbFile()
        val inspection = dbFile?.let { file ->
            runCatching { databaseRollback.inspect(file) }
                .onFailure { aapsLogger.error(LTag.APS, "HovorkaMpcShadow DB inspection failed", it) }
                .getOrNull()
        }
        _uiState.update { current ->
            current.copy(
                glucoseUnit = currentGlucoseUnit(),
                archiveStats = archiveStats,
                hovorkaDbRowCount = inspection?.hovorkaRowCount,
                dbStockCompatible = inspection?.stockCompatible
            )
        }
    }

    override suspend fun exportLogs(): File = withContext(NonCancellable + Dispatchers.IO) {
        val exported = logStore.exportBundle(resolveExportDir(), nowMs = dateUtil.now())
        val archiveStats = logStore.stats()
        _uiState.update { current ->
            current.copy(
                archiveStats = archiveStats,
                lastExportPath = exported.absolutePath
            )
        }
        exported
    }

    override suspend fun clearLogs() = withContext(NonCancellable + Dispatchers.IO) {
        logStore.clear()
        val archiveStats = logStore.stats()
        _uiState.update { current ->
            current.copy(archiveStats = archiveStats)
        }
    }

    override suspend fun purgeHovorkaDatabaseRows(): RollbackReport = withContext(NonCancellable + Dispatchers.IO) {
        if (activePlugin.activeAPS is HovorkaMpcPlugin) {
            throw IllegalStateException(
                "Switch active APS away from Hovorka MPC before removing its saved history."
            )
        }
        val dbFile = resolveDbFile()
            ?: throw IllegalStateException("Database file is unavailable (in-memory database)")
        val report = databaseRollback.purgeHovorkaRows(
            dbFile = dbFile,
            exportDir = resolveExportDir(),
            nowMs = dateUtil.now()
        )
        _uiState.update { current ->
            current.copy(
                hovorkaDbRowCount = 0L,
                dbStockCompatible = report.stockCompatible,
                lastRollbackSummary = HovorkaShadowUiState.RollbackUiSummary(
                    exportedFilePath = report.exportedFile?.absolutePath,
                    purgedRowCount = report.purgedRowCount,
                    remainingRowsCount = report.remainingRowsCount,
                    stockCompatible = report.stockCompatible
                )
            )
        }
        report
    }

    @VisibleForTesting
    suspend fun awaitLastCycle() {
        lastCycleJob?.join()
    }

    internal fun observedEvents(): Long = eventsObserved.get()

    private fun onLiveLoopGuiEvent() {
        if (!isEnabled()) return
        if (activePlugin.activeAPS is HovorkaMpcPlugin) {
            _uiState.update {
                it.copy(statusMessage = rh.gs(TextRef.AndroidRes(R.string.closedloop_shadow_status_skipped_live_hovorka)))
            }
            return
        }
        val lastRun = loop.lastRun ?: return
        val rawRequest = lastRun.request ?: return
        val dedupeKey = lastRun.lastAPSRun to rawRequest.date
        val previous = lastDedupeKey.get()
        if (previous == dedupeKey || !lastDedupeKey.compareAndSet(previous, dedupeKey)) return

        val liveSnapshot = captureLiveSnapshot(
            lastRun = lastRun,
            liveResult = lastRun.constraintsProcessed ?: rawRequest
        )
        val scope = shadowScope ?: return
        lastCycleJob = scope.launch {
            runShadowCycle(liveSnapshot)
        }
    }

    private suspend fun runShadowCycle(live: CapturedLiveCycle) {
        cycleMutex.withLock {
            val wallStartNs = System.nanoTime()
            var scheduledBasalUph: Double? = null
            var glucoseMgdl: Double? = live.glucoseMgdl
            var iobUnits: Double? = live.iobUnits
            var cobGrams: Double? = live.cobGrams

            var timedOut = false
            var errorMessage: String? = null
            var shadowDecision: ShadowLogDecision

            try {
                shadowDecision = withTimeout(shadowTimeoutMs) {
                    val currentPumpIdentity = cyclePreparer.currentPumpIdentity()
                    if (lastPumpIdentity != null && currentPumpIdentity != lastPumpIdentity) {
                        aapsLogger.info(LTag.APS, "HovorkaMpcShadow resetting controller after pump change $lastPumpIdentity -> $currentPumpIdentity")
                        controller.onRestart()
                        lastProcessedGlucoseDateMs = Long.MIN_VALUE
                        siteChangeWatermarkInitialized = false
                        lastHandledSiteChangeMs = Long.MIN_VALUE
                    }
                    lastPumpIdentity = currentPumpIdentity

                    when (
                        val prep = cyclePreparer.prepare(
                            tempBasalFallback = false,
                            lastProcessedGlucoseDateMs = lastProcessedGlucoseDateMs,
                            nowOverrideMs = live.timestampMs,
                            readOnly = true,
                            maxFutureSkewMs = 0L
                        )
                    ) {
                        is CyclePreparationResult.Aborted -> {
                            ShadowLogDecision(
                                algorithm = APSResult.Algorithm.HOVORKA_MPC.name,
                                reason = prep.reason,
                                valid = false,
                                wallClockMs = elapsedMs(wallStartNs),
                                timedOut = false,
                                error = prep.reason
                            )
                        }
                        is CyclePreparationResult.Ready -> {
                            val prepared = prep.cycle
                            scheduledBasalUph = prepared.scheduledBasalUph
                            glucoseMgdl = prepared.glucoseStatus.glucose
                            iobUnits = prepared.iobTotal.iob
                            cobGrams = prepared.mealData.mealCOB

                            handleSiteChangeLocked(prepared.latestSiteChangeMs, prepared.nowMs)

                            beforeStepHook?.invoke()
                            val stepResult = controllerStepOverride?.invoke(prepared.request)
                                ?: controller.step(prepared.request)
                            lastProcessedGlucoseDateMs = prepared.glucoseStatus.date

                            buildShadowDecision(
                                result = stepResult,
                                constraints = prepared.constraints,
                                wallClockMs = elapsedMs(wallStartNs)
                            )
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                timedOut = true
                errorMessage = "Shadow cycle timed out after ${shadowTimeoutMs}ms"
                aapsLogger.warn(LTag.APS, "HovorkaMpcShadow $errorMessage")
                shadowDecision = ShadowLogDecision(
                    algorithm = APSResult.Algorithm.HOVORKA_MPC.name,
                    reason = errorMessage,
                    valid = false,
                    wallClockMs = elapsedMs(wallStartNs),
                    timedOut = true,
                    error = errorMessage
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                aapsLogger.error(LTag.APS, "HovorkaMpcShadow cycle failed", e)
                shadowDecision = ShadowLogDecision(
                    algorithm = APSResult.Algorithm.HOVORKA_MPC.name,
                    reason = errorMessage,
                    valid = false,
                    wallClockMs = elapsedMs(wallStartNs),
                    timedOut = false,
                    error = errorMessage
                )
            }

            val recordTimestampMs = live.timestampMs
                .takeIf { it in ShadowLogRecord.MIN_EPOCH_MS until ShadowLogRecord.MAX_EPOCH_MS }
                ?: dateUtil.now()
            val liveDecision = live.toLogDecision(scheduledBasalUph)
            val record = ShadowLogRecord(
                timestampMs = recordTimestampMs,
                glucoseMgdl = finiteOrNull(glucoseMgdl),
                iobUnits = finiteOrNull(iobUnits),
                cobGrams = finiteOrNull(cobGrams),
                scheduledBasalUph = nonNegativeFiniteOrNull(scheduledBasalUph),
                live = liveDecision,
                shadow = shadowDecision
            )

            var logged = false
            try {
                withContext(Dispatchers.IO) { logStore.append(record) }
                logged = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val writeError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                aapsLogger.error(LTag.APS, "HovorkaMpcShadow failed to write shadow record", e)
                errorMessage = errorMessage ?: writeError
                val fallbackRecord = ShadowLogRecord(
                    timestampMs = recordTimestampMs,
                    live = ShadowLogDecision(algorithm = live.algorithm, valid = live.valid),
                    shadow = ShadowLogDecision(
                        algorithm = APSResult.Algorithm.HOVORKA_MPC.name,
                        valid = false,
                        wallClockMs = elapsedMs(wallStartNs),
                        timedOut = timedOut,
                        error = "Shadow log write failed: $writeError"
                    )
                )
                try {
                    withContext(Dispatchers.IO) { logStore.append(fallbackRecord) }
                    logged = true
                } catch (ce: CancellationException) {
                    throw ce
                } catch (fallbackFailure: Exception) {
                    aapsLogger.error(LTag.APS, "HovorkaMpcShadow fallback error record write failed", fallbackFailure)
                }
            }

            val archiveStats = try {
                withContext(Dispatchers.IO) { logStore.stats() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                _uiState.value.archiveStats
            }
            val isError = shadowDecision.error != null || errorMessage != null || !logged
            _uiState.update { current ->
                current.copy(
                    statusMessage = null,
                    glucoseUnit = currentGlucoseUnit(),
                    cyclesLogged = current.cyclesLogged + if (logged) 1L else 0L,
                    errorCount = current.errorCount + if (isError && !timedOut) 1L else 0L,
                    timeoutCount = current.timeoutCount + if (timedOut) 1L else 0L,
                    lastCycleTimeMs = recordTimestampMs,
                    lastCycle = HovorkaShadowUiState.PairedCycleSummary(
                        glucoseMgdl = record.glucoseMgdl,
                        liveAlgorithm = liveDecision.algorithm,
                        liveRateUph = liveDecision.rateUph,
                        liveDurationMinutes = liveDecision.durationMinutes,
                        liveSmbUnits = liveDecision.bolusUnits,
                        shadowRateUph = shadowDecision.rateUph,
                        shadowDurationMinutes = shadowDecision.durationMinutes,
                        shadowSmbUnits = shadowDecision.bolusUnits,
                        shadowValid = shadowDecision.valid,
                        shadowTimedOut = shadowDecision.timedOut,
                        shadowError = shadowDecision.error,
                        shadowLimitingFactor = shadowDecision.limitingFactor,
                        shadowSolverLatencyMs = shadowDecision.solverLatencyMs,
                        shadowWallClockMs = shadowDecision.wallClockMs
                    ),
                    archiveStats = archiveStats
                )
            }
        }
    }

    private fun handleSiteChangeLocked(latestSiteChangeMs: Long?, nowMs: Long) {
        if (!siteChangeWatermarkInitialized) {
            siteChangeWatermarkInitialized = true
            lastHandledSiteChangeMs = latestSiteChangeMs ?: Long.MIN_VALUE
            return
        }
        val lookbackStartMs = nowMs - 600L * 60_000L
        if (latestSiteChangeMs == null) {
            if (lastHandledSiteChangeMs > lookbackStartMs) {
                lastHandledSiteChangeMs = lookbackStartMs
            }
            return
        }
        if (latestSiteChangeMs < lastHandledSiteChangeMs) {
            lastHandledSiteChangeMs = latestSiteChangeMs
            return
        }
        if (latestSiteChangeMs > lastHandledSiteChangeMs) {
            controller.onInfusionSetChanged()
            lastHandledSiteChangeMs = latestSiteChangeMs
            aapsLogger.info(LTag.APS, "HovorkaMpcShadow detected AAPS Site Change event at $latestSiteChangeMs; reset infusion set failure state")
        }
    }

    private fun buildShadowDecision(
        result: HovorkaCycleResult,
        constraints: MpcConstraints,
        wallClockMs: Double
    ): ShadowLogDecision {
        val cmd = result.command
        val validationFailure = HovorkaCyclePreparer.validateCommand(
            cmd = cmd,
            constraints = constraints,
            tempBasalFallback = false
        )
        val rawRate = cmd.rateUph
        val rawDuration = cmd.durationMinutes
        val hasValidPair = rawRate != null && rawDuration != null &&
            rawRate.isFinite() && rawRate >= 0.0 && rawDuration >= 0
        val rateUph = if (hasValidPair) rawRate else null
        val durationMinutes = if (hasValidPair) rawDuration else null
        val bolusUnits = nonNegativeFiniteOrNull(cmd.bolusUnits)
        val snap = result.estimatorSnapshot
        val estPlasma = snap?.let {
            finiteOrNull(HovorkaUnits.mmolToMgdl(it.state.plasmaGlucoseMmol(it.adaptedParameters)))
        }
        val solverMs = nonNegativeFiniteOrNull(result.solveResult?.elapsedMs)
        val violations = result.safetyResult?.violations?.map { it.name }.orEmpty()

        return ShadowLogDecision(
            algorithm = APSResult.Algorithm.HOVORKA_MPC.name,
            rateUph = rateUph,
            durationMinutes = durationMinutes,
            bolusUnits = bolusUnits,
            eventualBgMgdl = finiteOrNull(cmd.eventualBgMgdl),
            targetBgMgdl = finiteOrNull(cmd.targetBgMgdl),
            reason = validationFailure ?: cmd.reason,
            valid = validationFailure == null && cmd.valid,
            limitingFactor = cmd.limitingFactor,
            estimatedPlasmaMgdl = estPlasma,
            fluxCorrectionMmolPerMin = finiteOrNull(snap?.glucoseFluxCorrectionMmolPerMin),
            uamPhase = result.uamStatus?.phase?.name,
            pSens = finiteOrNull(snap?.deviates?.pSens),
            pAg = finiteOrNull(snap?.deviates?.pAg),
            supervisorViolations = violations,
            setFailureState = result.setFailureStatus?.state?.name,
            cumulativeUnabsorbedUnits = finiteOrNull(result.setFailureStatus?.cumulativeUnabsorbedUnits),
            solverLatencyMs = solverMs,
            wallClockMs = nonNegativeFiniteOrNull(wallClockMs),
            timedOut = false,
            error = validationFailure
        )
    }

    private fun captureLiveSnapshot(lastRun: Loop.LastRun, liveResult: APSResult): CapturedLiveCycle {
        val rt = runCatching { liveResult.rawData() as? RT }.getOrNull()
        val timestampMs = lastRun.lastAPSRun.takeIf { it > 0L }
            ?: liveResult.date.takeIf { it > 0L }
            ?: dateUtil.now()
        return CapturedLiveCycle(
            timestampMs = timestampMs,
            algorithm = liveResult.algorithm.name,
            isTempBasalRequested = liveResult.isTempBasalRequested,
            rate = liveResult.rate,
            duration = liveResult.duration,
            usePercent = liveResult.usePercent,
            percent = liveResult.percent,
            smb = liveResult.smb,
            eventualBg = rt?.eventualBG,
            targetBg = liveResult.targetBG,
            reason = liveResult.reason,
            valid = !liveResult.stoppedEarly,
            glucoseMgdl = liveResult.glucoseStatus?.glucose ?: rt?.bg,
            iobUnits = liveResult.iob?.iob ?: rt?.IOB,
            cobGrams = liveResult.mealData?.mealCOB ?: rt?.COB
        )
    }

    private fun resolveExportDir(): File =
        exportDirOverride ?: File(context.getExternalFilesDir(null) ?: context.filesDir, "closedloop/exports")

    private fun resolveDbFile(): File? {
        dbFileOverride?.let { return it.takeIf { f -> f.isFile } }
        if (databaseConfig.inMemory || databaseConfig.fileName.isBlank()) return null
        return context.getDatabasePath(databaseConfig.fileName)?.takeIf { it.isFile }
    }

    private fun currentGlucoseUnit(): GlucoseUnit =
        runCatching { profileFunction.getUnits() }.getOrNull() ?: GlucoseUnit.MGDL

    private fun elapsedMs(startNs: Long): Double =
        ((System.nanoTime() - startNs).coerceAtLeast(0L)) / 1_000_000.0

    private fun finiteOrNull(value: Double?): Double? =
        value?.takeIf { it.isFinite() }

    private fun nonNegativeFiniteOrNull(value: Double?): Double? =
        value?.takeIf { it.isFinite() && it >= 0.0 }

    private data class CapturedLiveCycle(
        val timestampMs: Long,
        val algorithm: String,
        val isTempBasalRequested: Boolean,
        val rate: Double,
        val duration: Int,
        val usePercent: Boolean,
        val percent: Int,
        val smb: Double,
        val eventualBg: Double?,
        val targetBg: Double,
        val reason: String,
        val valid: Boolean,
        val glucoseMgdl: Double?,
        val iobUnits: Double?,
        val cobGrams: Double?
    ) {

        fun toLogDecision(scheduledBasalUph: Double?): ShadowLogDecision {
            val resolvedRate = when {
                !isTempBasalRequested || duration < 0 -> null
                rate.isFinite() && rate >= 0.0 -> rate
                usePercent && percent >= 0 && scheduledBasalUph != null && scheduledBasalUph.isFinite() && scheduledBasalUph >= 0.0 ->
                    scheduledBasalUph * percent / 100.0
                else -> null
            }
            val resolvedDuration = if (resolvedRate != null) duration else null
            return ShadowLogDecision(
                algorithm = algorithm,
                rateUph = resolvedRate,
                durationMinutes = resolvedDuration,
                bolusUnits = smb.takeIf { it.isFinite() && it >= 0.0 },
                eventualBgMgdl = eventualBg?.takeIf { it.isFinite() },
                targetBgMgdl = targetBg.takeIf { it.isFinite() && it > 0.0 },
                reason = reason,
                valid = valid,
                timedOut = false
            )
        }
    }

    companion object {

        const val DEFAULT_SHADOW_TIMEOUT_MS = 2_000L
    }
}
