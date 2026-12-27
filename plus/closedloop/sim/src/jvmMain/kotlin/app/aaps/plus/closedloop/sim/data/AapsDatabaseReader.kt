package app.aaps.plus.closedloop.sim.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.TimeStamped
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import app.aaps.database.AppRepository
import app.aaps.database.DATABASE_VERSION
import app.aaps.database.di.JvmAppDatabaseBuilder
import app.aaps.database.entities.APSResult
import app.aaps.database.persistence.converters.fromDb
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files

class AapsDatabaseReadException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Reads therapy history from a copy of `androidaps.db`, on a plain JVM.
 *
 * Room writes to every database it opens, so it is given a private scratch copy, which is deleted afterwards. A
 * `-wal` file next to the database holds its newest records and is copied along.
 */
object AapsDatabaseReader {

    private const val SQLITE_HEADER = "SQLite format 3\u0000"
    private const val MS_PER_DAY = 86_400_000L

    /** Longer than any insulin action and than the 7 days dynamic ISF looks back. */
    private const val LOOKBACK_MS = 8 * MS_PER_DAY

    /** Enough to find the order behind a temporary basal that already runs at the first cycle. */
    private const val DECISION_LOOKBACK_MS = MS_PER_DAY
    private const val READING_SPAN_MS = 300_000L

    private val json = Json {
        ignoreUnknownKeys = true
        allowSpecialFloatingPointValues = true
        coerceInputValues = true
    }

    fun read(
        database: File,
        zoneId: String,
        startMs: Long? = null,
        endMs: Long? = null,
        label: String = "androidaps.db"
    ): HistoricalDataset = read(database, zoneId, startMs, endMs, label, scratchParent = null)

    internal fun read(
        database: File,
        zoneId: String,
        startMs: Long? = null,
        endMs: Long? = null,
        label: String = "androidaps.db",
        scratchParent: File?
    ): HistoricalDataset {
        requireSqlite(database)
        val scratch = (
            if (scratchParent != null) Files.createTempDirectory(scratchParent.toPath(), "aaps-replay-")
            else Files.createTempDirectory("aaps-replay-")
            ).toFile()
        try {
            val copy = File(scratch, "androidaps.db")
            database.copyTo(copy)
            File(database.path + "-wal").takeIf { it.exists() }?.copyTo(File(copy.path + "-wal"))
            val raw = BundledSQLiteDriver().open(copy.path).let { connection ->
                try {
                    requireCurrentSchema(connection, database)
                    readRaw(connection, database, startMs, endMs)
                } finally {
                    connection.close()
                }
            }
            return JvmAppDatabaseBuilder().provideAppRepository(copy.path).use { repository ->
                try {
                    runBlocking { load(repository, raw, TimeZone.of(zoneId), zoneId, label) }
                } catch (e: IllegalStateException) {
                    throw AapsDatabaseReadException("Room refused $database although its schema version is $DATABASE_VERSION. It was probably written by a different build: ${e.message}", e)
                }
            }
        } catch (e: SQLiteException) {
            throw AapsDatabaseReadException("$database cannot be read; the copy is probably damaged or incomplete: ${e.message}", e)
        } finally {
            if (!scratch.deleteRecursively()) System.err.println("Could not delete the scratch copy of your therapy data. Delete it yourself: $scratch")
        }
    }

    private fun requireSqlite(database: File) {
        if (!database.isFile) throw AapsDatabaseReadException("No such database file: $database")
        val header = database.inputStream().use { it.readNBytes(SQLITE_HEADER.length) }
        if (String(header, Charsets.US_ASCII) != SQLITE_HEADER) throw AapsDatabaseReadException("Not a SQLite database: $database")
    }

    private fun requireCurrentSchema(connection: SQLiteConnection, database: File) {
        val version = connection.query("PRAGMA user_version") { it.getLong(0).toInt() }.first()
        if (version == DATABASE_VERSION) return
        val advice =
            if (version < DATABASE_VERSION) "The JVM reader has no migrations. Open the database once in an AAPS build with schema $DATABASE_VERSION, on an emulator, and copy it again."
            else "It comes from a newer AAPS build. Run the reader from a checkout with that schema."
        throw AapsDatabaseReadException("$database has schema version $version, but this reader needs version $DATABASE_VERSION. $advice")
    }

    /** What no repository query returns: the invalid readings, and the device statuses already uploaded. */
    private class RawRows(val startMs: Long, val endMs: Long, val invalidGlucoseIds: List<Long>, val statuses: List<Status>, val hasUnknownAlgorithm: Boolean)

    private class Status(val timestamp: Long, val suggested: String?, val enacted: String?)

    private fun readRaw(connection: SQLiteConnection, database: File, startMs: Long?, endMs: Long?): RawRows {
        fun edge(aggregate: String) = connection.query("SELECT $aggregate(timestamp) FROM glucoseValues WHERE referenceId IS NULL AND isValid = 1") { if (it.isNull(0)) null else it.getLong(0) }.first()
        val start = startMs ?: edge("MIN")
        val end = endMs ?: edge("MAX")?.plus(READING_SPAN_MS)
        if (start == null || end == null) throw AapsDatabaseReadException("$database holds no valid glucose values, so it needs an explicit time range")
        if (end <= start) throw AapsDatabaseReadException("The requested time range is empty")
        val range = "timestamp >= ${start - LOOKBACK_MS} AND timestamp < $end"
        val known = APSResult.Algorithm.entries.joinToString { "'${it.name}'" }
        return RawRows(
            startMs = start,
            endMs = end,
            invalidGlucoseIds = connection.query("SELECT id FROM glucoseValues WHERE referenceId IS NULL AND (isValid = 0 OR value < 39) AND $range") { it.getLong(0) },
            statuses = connection.query("SELECT timestamp, suggested, enacted FROM deviceStatus WHERE $range") { Status(it.getLong(0), it.textOrNull(1), it.textOrNull(2)) },
            hasUnknownAlgorithm = connection.query("SELECT COUNT(*) FROM apsResults WHERE algorithm NOT IN ($known) AND timestamp >= ${start - DECISION_LOOKBACK_MS} AND timestamp < $end") { it.getLong(0) }.first() > 0
        )
    }

    private suspend fun load(repository: AppRepository, raw: RawRows, zone: TimeZone, zoneId: String, label: String): HistoricalDataset {
        val from = raw.startMs - LOOKBACK_MS
        val gaps = mutableListOf<DataGap>()
        val glucose = repository.compatGetBgReadingsDataFromTime(from, raw.endMs - 1, true).map { it.fromDb() } +
            raw.invalidGlucoseIds.mapNotNull { repository.findBgReadingById(it)?.fromDb() }

        var unreadable = 0
        val decisions = mutableListOf<RecordedDecision>()
        if (raw.hasUnknownAlgorithm) {
            gaps += DataGap(DataGapKind.UNREADABLE_RECORDED_DECISIONS, "apsResults names an algorithm this build does not know in the requested time, so the table is skipped")
        } else {
            // A row is some 20 kB, and a phone keeps months of them.
            for (dayStart in raw.startMs - DECISION_LOOKBACK_MS - 1 until raw.endMs step MS_PER_DAY) {
                repository.getApsResults(dayStart + 1, minOf(dayStart + MS_PER_DAY, raw.endMs - 1)).filter { it.isValid && it.referenceId == null }.forEach { row ->
                    val decision = decision(row, zone)
                    if (decision == null) unreadable++ else decisions += decision
                }
            }
        }
        raw.statuses.forEach { status ->
            listOf(status.suggested to DecisionOrigin.NIGHTSCOUT_SUGGESTED, status.enacted to DecisionOrigin.NIGHTSCOUT_ENACTED).forEach { (text, origin) ->
                val document = LenientJson.objectOrNull(text)
                if (document != null && document.isNotEmpty()) DecisionJson.parse(document, origin, status.timestamp, zone)?.let { decisions += it }
                else if (text != null && document == null) unreadable++
            }
        }
        if (unreadable > 0) gaps += DataGap(DataGapKind.UNREADABLE_RECORDED_DECISIONS, "Stored decisions that are not readable JSON", unreadable)

        fun <T : TimeStamped> List<T>.untilEnd() = filter { it.timestamp < raw.endMs }
        return HistoricalDataset(
            source = DatasetSource.AAPS_DATABASE,
            label = label,
            zoneId = zoneId,
            windowStartMs = raw.startMs,
            windowEndMs = raw.endMs,
            glucose = glucose.distinctBy(GV::id),
            boluses = repository.getBolusesIncludingInvalidFromTime(from, true).map { it.fromDb() }.untilEnd(),
            carbs = repository.getCarbsIncludingInvalidFromTime(from, true).map { it.fromDb() }.untilEnd(),
            tempBasals = repository.getTemporaryBasalsStartingFromTimeIncludingInvalid(from, true).map { it.fromDb() }.untilEnd(),
            extendedBoluses = repository.getExtendedBolusStartingFromTimeIncludingInvalid(from, true).map { it.fromDb() }.untilEnd(),
            // A profile or temporary target set long ago may still be the running one.
            effectiveProfiles = repository.getEffectiveProfileSwitchesIncludingInvalidFromTime(0L, true).map { it.fromDb() }.untilEnd(),
            profileSwitches = repository.getProfileSwitchesIncludingInvalidFromTime(0L, true).map { it.fromDb() }.untilEnd(),
            tempTargets = repository.getTemporaryTargetDataIncludingInvalidFromTime(0L, true).map { it.fromDb() }.untilEnd(),
            therapyEvents = repository.getTherapyEventDataIncludingInvalidFromTime(from, true).map { it.fromDb() }.untilEnd(),
            decisions = DecisionJson.onePerCycle(decisions),
            readerGaps = gaps
        )
    }

    private fun decision(row: APSResult, zone: TimeZone): RecordedDecision? {
        val result = LenientJson.objectOrNull(row.resultJson) ?: return null
        return DecisionJson.parse(
            result, DecisionOrigin.APS_RESULT, row.timestamp, zone,
            mealData = decodeOrNull(MealData.serializer(), row.mealDataJson),
            // AutoISF stores a profile class of its own under the same column.
            oapsProfile = if (row.algorithm == APSResult.Algorithm.AUTO_ISF) null else decodeOrNull(OapsProfile.serializer(), row.profileJson)
        )?.copy(timestampMs = row.timestamp, timeIsUpload = false, algorithm = row.algorithm.name)
    }

    private fun <T> decodeOrNull(serializer: KSerializer<T>, text: String?): T? = text?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }

    private fun <T> SQLiteConnection.query(sql: String, row: (SQLiteStatement) -> T): List<T> {
        val statement = prepare(sql)
        try {
            return buildList { while (statement.step()) add(row(statement)) }
        } finally {
            statement.close()
        }
    }

    private fun SQLiteStatement.textOrNull(column: Int): String? = if (isNull(column)) null else getText(column)
}
