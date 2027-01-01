package app.aaps.plus.closedloop.shadow

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

class ShadowLogStore(
    private val logDir: File,
    private val maxRetentionDays: Int = DEFAULT_MAX_RETENTION_DAYS,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES
) {

    init {
        require(maxRetentionDays >= 0) { "maxRetentionDays must be non-negative" }
        require(maxTotalBytes > 0L) { "maxTotalBytes must be positive" }
    }

    private val lock = Any()
    private val json = Json

    fun encodeRecord(record: ShadowLogRecord): String {
        validate(record)
        return try {
            json.encodeToString(ShadowLogRecord.serializer(), record)
        } catch (e: SerializationException) {
            throw IllegalArgumentException(e.message ?: "malformed record", e)
        }
    }

    fun append(record: ShadowLogRecord): File = synchronized(lock) {
        val line = encodeRecord(record)
        if (!logDir.isDirectory) {
            if (logDir.exists() || !logDir.mkdirs()) throw IOException("Could not create shadow log directory: $logDir")
        }
        val file = File(logDir, dailyFileName(record.timestampMs))
        FileOutputStream(file, true).use { out ->
            out.write((line + "\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }
        prune(record.timestampMs, file.name)
        file
    }

    fun listFiles(): List<File> = synchronized(lock) { dailyFiles() }

    fun stats(): ShadowArchiveStats = synchronized(lock) {
        val files = dailyFiles()
        ShadowArchiveStats(
            fileCount = files.size,
            totalBytes = files.sumOf { it.length() },
            latestFileName = files.lastOrNull()?.name
        )
    }

    fun exportBundle(exportDir: File, nowMs: Long = System.currentTimeMillis()): File = synchronized(lock) {
        val files = dailyFiles()
        if (files.isEmpty()) throw IllegalStateException("No shadow log files to export")
        if (!exportDir.isDirectory) {
            if (exportDir.exists() || !exportDir.mkdirs()) throw IOException("Could not create shadow export directory: $exportDir")
        }
        val temp = File.createTempFile("shadow-export-", ".tmp", exportDir)
        try {
            temp.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (file in files) {
                    file.bufferedReader(Charsets.UTF_8).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            writer.write(line)
                            writer.append('\n')
                        }
                    }
                }
                writer.flush()
            }
            val target = exportTarget(exportDir, nowMs)
            Files.move(temp.toPath(), target.toPath())
            target
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
    }

    fun clear(): Int = synchronized(lock) {
        if (!logDir.isDirectory) 0 else dailyFiles().count { it.delete() }
    }

    private fun dailyFiles(): List<File> {
        if (!logDir.isDirectory) return emptyList()
        return logDir.listFiles()
            ?.filter { it.isFile && DAILY_NAME.matches(it.name) }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    private fun prune(recordTimestampMs: Long, activeName: String) {
        val recordDate = Instant.ofEpochMilli(recordTimestampMs).atOffset(ZoneOffset.UTC).toLocalDate()
        val cutoff = DAILY_FORMAT.format(recordDate.minusDays(maxRetentionDays.toLong()))
        for (file in dailyFiles()) {
            if (!DAILY_NAME.matches(file.name)) continue
            val date = file.name.substring("shadow-".length, "shadow-".length + "YYYY-MM-DD".length)
            if (file.name != activeName && date < cutoff) file.delete()
        }
        while (true) {
            val files = dailyFiles()
            if (files.size <= 1 || files.sumOf { it.length() } <= maxTotalBytes) break
            val oldest = files.firstOrNull { it.name != activeName } ?: break
            if (!oldest.delete()) break
        }
    }

    private fun exportTarget(exportDir: File, nowMs: Long): File {
        val base = "shadow-export-${EXPORT_FORMAT.format(Instant.ofEpochMilli(nowMs))}"
        var candidate = File(exportDir, "$base.ndjson")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(exportDir, "$base-$suffix.ndjson")
            suffix++
        }
        return candidate
    }

    companion object {

        const val DEFAULT_MAX_RETENTION_DAYS = 30
        const val DEFAULT_MAX_TOTAL_BYTES = 32L * 1024L * 1024L

        private val DAILY_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT).withZone(ZoneOffset.UTC)
        private val EXPORT_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT).withZone(ZoneOffset.UTC)
        private val DAILY_NAME = Regex("""shadow-\d{4}-\d{2}-\d{2}\.ndjson""")

        fun defaultDir(filesDir: File): File = File(filesDir, "closedloop/shadow")

        fun dailyFileName(timestampMs: Long): String = "shadow-${DAILY_FORMAT.format(Instant.ofEpochMilli(timestampMs))}.ndjson"

        private fun validate(record: ShadowLogRecord) {
            require(record.schemaVersion == ShadowLogRecord.SCHEMA) { "schemaVersion is not \"${ShadowLogRecord.SCHEMA}\"" }
            require(record.timestampMs in ShadowLogRecord.MIN_EPOCH_MS until ShadowLogRecord.MAX_EPOCH_MS) {
                "timestampMs is no time in epoch milliseconds"
            }
            requireNonNegativeFinite("scheduledBasalUph", record.scheduledBasalUph)
            requireFinite("glucoseMgdl", record.glucoseMgdl)
            requireFinite("iobUnits", record.iobUnits)
            requireFinite("cobGrams", record.cobGrams)
            validateDecision("live", record.live)
            validateDecision("shadow", record.shadow)
        }

        private fun validateDecision(side: String, decision: ShadowLogDecision) = with(decision) {
            require((rateUph == null) == (durationMinutes == null)) { "$side has rateUph or durationMinutes without the other" }
            requireNonNegativeFinite("$side.rateUph", rateUph)
            require(durationMinutes == null || durationMinutes >= 0) { "$side.durationMinutes is negative" }
            requireNonNegativeFinite("$side.bolusUnits", bolusUnits)
            requireNonNegativeFinite("$side.solverLatencyMs", solverLatencyMs)
            requireNonNegativeFinite("$side.wallClockMs", wallClockMs)
            requireFinite("$side.eventualBgMgdl", eventualBgMgdl)
            requireFinite("$side.targetBgMgdl", targetBgMgdl)
            requireFinite("$side.estimatedPlasmaMgdl", estimatedPlasmaMgdl)
            requireFinite("$side.fluxCorrectionMmolPerMin", fluxCorrectionMmolPerMin)
            requireFinite("$side.pSens", pSens)
            requireFinite("$side.pAg", pAg)
            requireFinite("$side.cumulativeUnabsorbedUnits", cumulativeUnabsorbedUnits)
        }

        private fun requireFinite(what: String, value: Double?) {
            require(value == null || value.isFinite()) { "$what is not finite" }
        }

        private fun requireNonNegativeFinite(what: String, value: Double?) {
            require(value == null || (value.isFinite() && value >= 0.0)) { "$what is negative or not finite" }
        }
    }
}
