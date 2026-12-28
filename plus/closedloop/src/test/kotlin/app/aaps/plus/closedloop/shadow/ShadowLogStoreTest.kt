package app.aaps.plus.closedloop.shadow

import app.aaps.plus.closedloop.sim.shadow.ShadowCycleRecord
import app.aaps.plus.closedloop.sim.shadow.ShadowDecisionSnapshot
import app.aaps.plus.closedloop.sim.shadow.ShadowDivergenceAnalyzer
import app.aaps.plus.closedloop.sim.shadow.ShadowIngest
import app.aaps.plus.closedloop.sim.shadow.ShadowLogArchive
import app.aaps.plus.closedloop.sim.shadow.ShadowLogCodec
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Instant

internal class ShadowLogStoreTest {

    @TempDir
    lateinit var tempDir: File

    private val baseMs = Instant.parse("2026-01-10T12:00:00Z").toEpochMilli()

    private data class ArchiveRead(val records: List<ShadowCycleRecord>, val ingest: ShadowIngest)

    private val validLive = ShadowLogDecision(
        algorithm = "HOVORKA_MPC",
        rateUph = 1.0,
        durationMinutes = 30,
        bolusUnits = 0.0,
        eventualBgMgdl = 112.0,
        targetBgMgdl = 100.0,
        reason = "ok",
        valid = true,
        limitingFactor = "",
        estimatedPlasmaMgdl = 123.4,
        fluxCorrectionMmolPerMin = -0.01,
        uamPhase = "UAM_ACTIVE",
        pSens = 0.05,
        pAg = 0.08,
        supervisorViolations = emptyList(),
        setFailureState = null,
        cumulativeUnabsorbedUnits = 0.25,
        solverLatencyMs = 12.5,
        wallClockMs = 20.0,
        timedOut = false,
        error = null
    )

    private val validShadow = validLive.copy(rateUph = 1.15, reason = "shadow")

    private fun record(
        timestampMs: Long = baseMs,
        live: ShadowLogDecision = validLive,
        shadow: ShadowLogDecision = validShadow
    ) = ShadowLogRecord(
        timestampMs = timestampMs,
        glucoseMgdl = 140.0,
        iobUnits = 1.25,
        cobGrams = 30.0,
        scheduledBasalUph = 0.8,
        live = live,
        shadow = shadow
    )

    private fun ShadowLogRecord.toCycleRecord() = ShadowCycleRecord(
        schemaVersion = schemaVersion,
        timestampMs = timestampMs,
        glucoseMgdl = glucoseMgdl,
        iobUnits = iobUnits,
        cobGrams = cobGrams,
        scheduledBasalUph = scheduledBasalUph,
        live = live.toSnapshot(),
        shadow = shadow.toSnapshot()
    )

    private fun ShadowLogDecision.toSnapshot() = ShadowDecisionSnapshot(
        algorithm = algorithm,
        rateUph = rateUph,
        durationMinutes = durationMinutes,
        bolusUnits = bolusUnits,
        eventualBgMgdl = eventualBgMgdl,
        targetBgMgdl = targetBgMgdl,
        reason = reason,
        valid = valid,
        limitingFactor = limitingFactor,
        estimatedPlasmaMgdl = estimatedPlasmaMgdl,
        fluxCorrectionMmolPerMin = fluxCorrectionMmolPerMin,
        uamPhase = uamPhase,
        pSens = pSens,
        pAg = pAg,
        supervisorViolations = supervisorViolations,
        setFailureState = setFailureState,
        cumulativeUnabsorbedUnits = cumulativeUnabsorbedUnits,
        solverLatencyMs = solverLatencyMs,
        wallClockMs = wallClockMs,
        timedOut = timedOut,
        error = error
    )

    private fun readArchive(path: File): ArchiveRead = ShadowLogArchive(path).use { archive ->
        ArchiveRead(archive.records().toList(), archive.ingest())
    }

    @Test
    fun `constructor rejects negative retention days or non-positive total byte cap`() {
        assertThat(runCatching { ShadowLogStore(tempDir, maxRetentionDays = -1) }.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(runCatching { ShadowLogStore(tempDir, maxTotalBytes = 0L) }.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(runCatching { ShadowLogStore(tempDir, maxTotalBytes = -100L) }.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(ShadowLogStore(tempDir, maxRetentionDays = 0, maxTotalBytes = 1L)).isNotNull()
    }

    @Test
    fun `daily rotation splits records at UTC midnight`() {
        val store = ShadowLogStore(File(tempDir, "logs"))
        val before = Instant.parse("2026-01-10T23:59:59.999Z").toEpochMilli()
        val after = Instant.parse("2026-01-11T00:00:00Z").toEpochMilli()
        val next = Instant.parse("2026-01-11T12:00:00Z").toEpochMilli()

        val first = store.append(record(before))
        val second = store.append(record(after))
        val sameSecondFile = store.append(record(next))

        assertThat(first.name).isEqualTo("shadow-2026-01-10.ndjson")
        assertThat(second.name).isEqualTo("shadow-2026-01-11.ndjson")
        assertThat(sameSecondFile).isEqualTo(second)
        assertThat(first.readLines()).hasSize(1)
        assertThat(second.readLines()).hasSize(2)
        assertThat(store.listFiles()).containsExactly(first, second).inOrder()
        assertThat(store.stats()).isEqualTo(
            ShadowArchiveStats(
                fileCount = 2,
                totalBytes = first.length() + second.length(),
                latestFileName = "shadow-2026-01-11.ndjson"
            )
        )
        assertThat(ShadowLogStore.defaultDir(tempDir)).isEqualTo(File(tempDir, "closedloop/shadow"))
        assertThat(ShadowLogStore.dailyFileName(after)).isEqualTo("shadow-2026-01-11.ndjson")
    }

    @Test
    fun `invalid records are refused without touching the log`() {
        val store = ShadowLogStore(File(tempDir, "logs"))
        val valid = record()
        val written = store.append(valid)
        val before = written.readText()

        val cases = linkedMapOf(
            "wrong schema" to valid.copy(schemaVersion = "aapsplus-shadow-v2"),
            "timestamp before min" to valid.copy(timestampMs = ShadowLogRecord.MIN_EPOCH_MS - 1),
            "timestamp at max" to valid.copy(timestampMs = ShadowLogRecord.MAX_EPOCH_MS),
            "negative scheduled basal" to valid.copy(scheduledBasalUph = -0.1),
            "NaN scheduled basal" to valid.copy(scheduledBasalUph = Double.NaN),
            "infinite scheduled basal" to valid.copy(scheduledBasalUph = Double.POSITIVE_INFINITY),
            "NaN glucose" to valid.copy(glucoseMgdl = Double.NaN),
            "infinite iob" to valid.copy(iobUnits = Double.POSITIVE_INFINITY),
            "negative infinite cob" to valid.copy(cobGrams = Double.NEGATIVE_INFINITY),
            "live negative rate" to valid.copy(live = validLive.copy(rateUph = -0.1)),
            "live NaN rate" to valid.copy(live = validLive.copy(rateUph = Double.NaN)),
            "live infinite rate" to valid.copy(live = validLive.copy(rateUph = Double.POSITIVE_INFINITY)),
            "live negative duration" to valid.copy(live = validLive.copy(durationMinutes = -1)),
            "live rate without duration" to valid.copy(live = validLive.copy(durationMinutes = null)),
            "live duration without rate" to valid.copy(live = validLive.copy(rateUph = null)),
            "live negative bolus" to valid.copy(live = validLive.copy(bolusUnits = -0.01)),
            "live NaN bolus" to valid.copy(live = validLive.copy(bolusUnits = Double.NaN)),
            "live negative solver latency" to valid.copy(live = validLive.copy(solverLatencyMs = -1.0)),
            "live infinite solver latency" to valid.copy(live = validLive.copy(solverLatencyMs = Double.POSITIVE_INFINITY)),
            "live negative wall clock" to valid.copy(live = validLive.copy(wallClockMs = -1.0)),
            "live NaN wall clock" to valid.copy(live = validLive.copy(wallClockMs = Double.NaN)),
            "shadow negative rate" to valid.copy(shadow = validShadow.copy(rateUph = -1.0)),
            "shadow NaN rate" to valid.copy(shadow = validShadow.copy(rateUph = Double.NaN)),
            "shadow negative duration" to valid.copy(shadow = validShadow.copy(durationMinutes = -1)),
            "shadow rate without duration" to valid.copy(shadow = validShadow.copy(durationMinutes = null)),
            "shadow duration without rate" to valid.copy(shadow = validShadow.copy(rateUph = null)),
            "shadow negative bolus" to valid.copy(shadow = validShadow.copy(bolusUnits = -0.2)),
            "shadow infinite bolus" to valid.copy(shadow = validShadow.copy(bolusUnits = Double.POSITIVE_INFINITY)),
            "live infinite eventual bg" to valid.copy(live = validLive.copy(eventualBgMgdl = Double.POSITIVE_INFINITY)),
            "live NaN target bg" to valid.copy(live = validLive.copy(targetBgMgdl = Double.NaN)),
            "live infinite estimated plasma" to valid.copy(live = validLive.copy(estimatedPlasmaMgdl = Double.POSITIVE_INFINITY)),
            "live NaN flux correction" to valid.copy(live = validLive.copy(fluxCorrectionMmolPerMin = Double.NaN)),
            "live infinite pSens" to valid.copy(live = validLive.copy(pSens = Double.POSITIVE_INFINITY)),
            "live NaN pAg" to valid.copy(live = validLive.copy(pAg = Double.NaN)),
            "live NaN unabsorbed" to valid.copy(live = validLive.copy(cumulativeUnabsorbedUnits = Double.NaN)),
            "shadow infinite eventual bg" to valid.copy(shadow = validShadow.copy(eventualBgMgdl = Double.POSITIVE_INFINITY)),
            "shadow NaN target bg" to valid.copy(shadow = validShadow.copy(targetBgMgdl = Double.NaN)),
            "shadow infinite estimated plasma" to valid.copy(shadow = validShadow.copy(estimatedPlasmaMgdl = Double.POSITIVE_INFINITY)),
            "shadow NaN flux correction" to valid.copy(shadow = validShadow.copy(fluxCorrectionMmolPerMin = Double.NaN)),
            "shadow infinite pSens" to valid.copy(shadow = validShadow.copy(pSens = Double.POSITIVE_INFINITY)),
            "shadow NaN pAg" to valid.copy(shadow = validShadow.copy(pAg = Double.NaN)),
            "shadow NaN unabsorbed" to valid.copy(shadow = validShadow.copy(cumulativeUnabsorbedUnits = Double.NaN)),
            "shadow negative solver latency" to valid.copy(shadow = validShadow.copy(solverLatencyMs = -1.0)),
            "shadow infinite wall clock" to valid.copy(shadow = validShadow.copy(wallClockMs = Double.POSITIVE_INFINITY))
        )

        for ((name, bad) in cases) {
            val encodeError = runCatching { store.encodeRecord(bad) }.exceptionOrNull()
            assertWithMessage("encode $name").that(encodeError).isInstanceOf(IllegalArgumentException::class.java)
            val appendError = runCatching { store.append(bad) }.exceptionOrNull()
            assertWithMessage("append $name").that(appendError).isInstanceOf(IllegalArgumentException::class.java)
        }

        assertThat(written.readText()).isEqualTo(before)
        assertThat(written.readLines()).hasSize(1)
        assertThat(store.listFiles()).containsExactly(written)

        val untouchedDir = File(tempDir, "never-created")
        val untouchedStore = ShadowLogStore(untouchedDir)
        val invalidError = runCatching { untouchedStore.append(valid.copy(schemaVersion = "bad")) }.exceptionOrNull()
        assertThat(invalidError).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(untouchedDir.exists()).isFalse()
    }

    @Test
    fun `retention removes daily files older than the retention window`() {
        val store = ShadowLogStore(tempDir, maxRetentionDays = 3, maxTotalBytes = Long.MAX_VALUE)
        for (date in listOf("2026-01-01", "2026-01-02", "2026-01-03", "2026-01-04", "2026-01-05")) {
            store.append(record(Instant.parse("${date}T12:00:00Z").toEpochMilli()))
        }

        assertThat(store.listFiles().map { it.name }).containsExactly(
            "shadow-2026-01-02.ndjson",
            "shadow-2026-01-03.ndjson",
            "shadow-2026-01-04.ndjson",
            "shadow-2026-01-05.ndjson"
        ).inOrder()
    }

    @Test
    fun `total byte cap removes oldest files until within the limit`() {
        val perFileBytes = (ShadowLogStore(tempDir).encodeRecord(record()) + "\n").toByteArray(Charsets.UTF_8).size.toLong()
        val store = ShadowLogStore(tempDir, maxRetentionDays = 30, maxTotalBytes = perFileBytes * 2)
        for (date in listOf("2026-01-10", "2026-01-11", "2026-01-12")) {
            store.append(record(Instant.parse("${date}T12:00:00Z").toEpochMilli()))
        }

        assertThat(store.listFiles().map { it.name }).containsExactly(
            "shadow-2026-01-11.ndjson",
            "shadow-2026-01-12.ndjson"
        ).inOrder()
        assertThat(store.stats().totalBytes).isEqualTo(perFileBytes * 2)

        val aggressiveDir = File(tempDir, "aggressive")
        val aggressive = ShadowLogStore(aggressiveDir, maxRetentionDays = 30, maxTotalBytes = perFileBytes)
        for (date in listOf("2026-01-20", "2026-01-21", "2026-01-22")) {
            aggressive.append(record(Instant.parse("${date}T12:00:00Z").toEpochMilli()))
            if (date != "2026-01-22") {
                assertThat(aggressive.listFiles()).hasSize(1)
            }
        }
        assertThat(aggressive.listFiles().map { it.name }).containsExactly("shadow-2026-01-22.ndjson")
        assertThat(aggressive.stats().totalBytes).isEqualTo(perFileBytes)
    }

    @Test
    fun `export combines days in chronological order and clear resets the store`() {
        val logDir = File(tempDir, "logs")
        val exportDir = File(tempDir, "exports")
        val store = ShadowLogStore(logDir)
        val dayOne = Instant.parse("2026-02-01T10:00:00Z").toEpochMilli()
        val dayOneLater = Instant.parse("2026-02-01T10:05:00Z").toEpochMilli()
        val dayTwo = Instant.parse("2026-02-02T09:00:00Z").toEpochMilli()

        val emptyError = runCatching { store.exportBundle(exportDir) }.exceptionOrNull()
        assertThat(emptyError).isInstanceOf(IllegalStateException::class.java)
        assertThat(emptyError).hasMessageThat().isEqualTo("No shadow log files to export")

        store.append(record(dayTwo))
        store.append(record(dayOne))
        store.append(record(dayOneLater))
        assertThat(store.stats().fileCount).isEqualTo(2)
        assertThat(store.stats().latestFileName).isEqualTo("shadow-2026-02-02.ndjson")

        val exportNow = Instant.parse("2026-02-03T04:05:06Z").toEpochMilli()
        val exported = store.exportBundle(exportDir, nowMs = exportNow)
        assertThat(exported.name).isEqualTo("shadow-export-20260203-040506.ndjson")
        assertThat(exported.readLines()).containsExactly(
            store.encodeRecord(record(dayOne)),
            store.encodeRecord(record(dayOneLater)),
            store.encodeRecord(record(dayTwo))
        ).inOrder()
        assertThat(exportDir.listFiles()!!.filter { it.extension == "tmp" }).isEmpty()

        val second = store.exportBundle(exportDir, nowMs = exportNow)
        assertThat(second.name).isEqualTo("shadow-export-20260203-040506-1.ndjson")
        assertThat(second.readText()).isEqualTo(exported.readText())

        assertThat(store.clear()).isEqualTo(2)
        assertThat(store.listFiles()).isEmpty()
        assertThat(store.stats()).isEqualTo(ShadowArchiveStats())
        assertThat(store.clear()).isEqualTo(0)
        assertThat(runCatching { store.exportBundle(exportDir) }.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `records written by the store decode through the sim archive codec and analyzer`() {
        val logDir = File(tempDir, "logs")
        val store = ShadowLogStore(logDir)
        val start = Instant.parse("2026-03-01T23:50:00Z").toEpochMilli()
        fun at(minutes: Long) = start + minutes * 60_000L

        val records = listOf(
            record(at(0)),
            record(
                at(5),
                live = validLive.copy(
                    rateUph = null,
                    durationMinutes = null,
                    bolusUnits = 0.35,
                    reason = "leave running"
                ),
                shadow = validShadow.copy(
                    rateUph = 1.2,
                    durationMinutes = 30,
                    bolusUnits = 0.5,
                    reason = "shadow smb"
                )
            ),
            record(
                at(10),
                live = validLive.copy(rateUph = 0.0, durationMinutes = 0, bolusUnits = 0.0, reason = "cancel tbr"),
                shadow = validShadow.copy(rateUph = 0.0, durationMinutes = 0, bolusUnits = 0.0, reason = "cancel tbr")
            ),
            record(
                at(15),
                live = validLive.copy(
                    rateUph = 1.1,
                    durationMinutes = 30,
                    bolusUnits = 0.6,
                    reason = "smb",
                    supervisorViolations = listOf("max_iob"),
                    setFailureState = "SMB_CAPPED"
                ),
                shadow = validShadow.copy(
                    rateUph = 1.25,
                    durationMinutes = 30,
                    bolusUnits = 0.8,
                    reason = "smb",
                    cumulativeUnabsorbedUnits = 0.7,
                    supervisorViolations = listOf("max_iob"),
                    setFailureState = "SMB_CAPPED"
                )
            ).copy(glucoseMgdl = null, iobUnits = null, cobGrams = null, scheduledBasalUph = null),
            record(
                at(20),
                live = validLive.copy(
                    rateUph = null,
                    durationMinutes = null,
                    bolusUnits = null,
                    reason = "wait",
                    eventualBgMgdl = null
                ),
                shadow = validShadow.copy(
                    rateUph = null,
                    durationMinutes = null,
                    bolusUnits = null,
                    reason = "timeout",
                    valid = false,
                    timedOut = true,
                    solverLatencyMs = 950.0,
                    wallClockMs = 1100.0,
                    supervisorViolations = listOf("solver_timeout")
                )
            ),
            record(
                at(25),
                live = validLive.copy(rateUph = 0.6, durationMinutes = 30, bolusUnits = 0.0, reason = "fallback"),
                shadow = validShadow.copy(
                    rateUph = null,
                    durationMinutes = null,
                    bolusUnits = null,
                    reason = "error",
                    valid = false,
                    timedOut = false,
                    error = "solver failed",
                    setFailureState = "SOLVER_ERROR",
                    supervisorViolations = listOf("safety_rejected"),
                    uamPhase = null
                )
            )
        )
        val expected = records.map { it.toCycleRecord() }

        for ((index, record) in records.withIndex()) {
            val line = store.encodeRecord(record)
            assertThat(line).isEqualTo(ShadowLogCodec.encode(expected[index]))
            assertThat(store.append(record)).isNotNull()
        }
        assertThat(store.listFiles().map { it.name }).containsExactly(
            "shadow-2026-03-01.ndjson",
            "shadow-2026-03-02.ndjson"
        ).inOrder()

        val fromDir = readArchive(logDir)
        assertThat(fromDir.records).containsExactlyElementsIn(expected).inOrder()
        assertThat(fromDir.ingest.files).isEqualTo(2)
        assertThat(fromDir.ingest.malformedLines).isEqualTo(0)
        assertThat(fromDir.ingest.damagedFiles).isEmpty()
        assertThat(fromDir.ingest.duplicates).isEqualTo(0)

        val exported = store.exportBundle(File(tempDir, "exports"), nowMs = Instant.parse("2026-03-02T00:00:30Z").toEpochMilli())
        assertThat(exported.readLines().map { ShadowLogCodec.decode(it) }).containsExactlyElementsIn(expected).inOrder()

        val fromBundle = readArchive(exported)
        assertThat(fromBundle.records).containsExactlyElementsIn(expected).inOrder()
        assertThat(fromBundle.ingest.files).isEqualTo(1)
        assertThat(fromBundle.ingest.malformedLines).isEqualTo(0)
        assertThat(fromBundle.ingest.damagedFiles).isEmpty()

        val analyzer = ShadowDivergenceAnalyzer()
        fromDir.records.forEach(analyzer::add)
        val report = analyzer.report(fromDir.ingest)
        assertThat(report.ingest).isEqualTo(fromDir.ingest)
        assertThat(report.totalCycles).isEqualTo(6L)
        assertThat(report.validShadowCycles).isEqualTo(4L)
        assertThat(report.timeouts).isEqualTo(1L)
        assertThat(report.errors).isEqualTo(1L)
        assertThat(report.otherInvalidCycles).isEqualTo(0L)
        assertThat(report.comparedCycles).isEqualTo(4L)
        assertThat(report.firstTimestampMs).isEqualTo(at(0))
        assertThat(report.lastTimestampMs).isEqualTo(at(25))
        assertThat(report.solverLatency.samples).isEqualTo(6L)
        assertThat(report.wallClock.samples).isEqualTo(6L)
        assertThat(report.setFailureStates).containsExactly("SMB_CAPPED", 1L, "SOLVER_ERROR", 1L)
        assertThat(report.supervisorViolations).containsExactly("max_iob", 1L, "solver_timeout", 1L, "safety_rejected", 1L)
        assertThat(report.basal.cycles).isEqualTo(4L)
        assertThat(report.basal.unknownCycles).isEqualTo(0L)
        assertThat(report.largestDivergences).isNotEmpty()

        val bundleAnalyzer = ShadowDivergenceAnalyzer()
        fromBundle.records.forEach(bundleAnalyzer::add)
        val bundleReport = bundleAnalyzer.report(fromBundle.ingest)
        assertThat(bundleReport.ingest).isEqualTo(fromBundle.ingest)
        assertThat(bundleReport.copy(ingest = report.ingest)).isEqualTo(report)
    }
}
