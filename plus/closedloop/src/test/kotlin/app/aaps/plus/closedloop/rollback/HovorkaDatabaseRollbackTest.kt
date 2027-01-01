package app.aaps.plus.closedloop.rollback

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLITE_DATA_TEXT
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

internal class HovorkaDatabaseRollbackTest {

    @TempDir
    lateinit var tempDir: File

    private val rollback = HovorkaDatabaseRollback()

    @Test
    fun `mixed database purges hovorka chain with backup and preserves everything else`() {
        val dbFile = createDatabase()
        val base = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        val nowMs = Instant.parse("2026-03-04T05:06:07Z").toEpochMilli()

        val (parentId, childId) = withConnection(dbFile) { connection ->
            insertApsResult(connection, timestamp = base + 1_000, algorithm = "SMB")
            val parent = insertApsResult(
                connection,
                timestamp = base + 2_000,
                algorithm = "HOVORKA_MPC",
                version = 3,
                dateCreated = base + 1_999,
                isValid = 1,
                referenceId = null,
                utcOffset = 3_600_000,
                glucoseStatusJson = """{"glucose":123.4}""",
                currentTempJson = """{"rate":0.8}""",
                iobDataJson = """{"iob":1.5}""",
                profileJson = """{"name":"profile"}""",
                autosensDataJson = """{"ratio":1.1}""",
                mealDataJson = """{"carbs":20.0}""",
                resultJson = """{"rate":1.1}""",
                nightscoutSystemId = "ns-system",
                nightscoutId = "ns-id",
                pumpType = "PUMP",
                pumpSerial = "SER-1",
                temporaryId = 10,
                pumpId = 11,
                startId = 12,
                endId = 13
            )
            val child = insertApsResult(
                connection,
                timestamp = base + 3_000,
                algorithm = "HOVORKA_MPC",
                version = 2,
                dateCreated = base + 2_999,
                referenceId = parent,
                resultJson = """{"rate":0.0}"""
            )
            insertApsResult(connection, timestamp = base + 4_000, algorithm = "AMA")
            insertApsResult(connection, timestamp = base + 5_000, algorithm = "AUTO_ISF")
            insertApsResult(connection, timestamp = base + 6_000, algorithm = "UNKNOWN")
            insertTherapyRows(connection)
            parent to child
        }

        val therapyBefore = therapySnapshot(dbFile)
        val nonHovorkaBefore = nonHovorkaApsRows(dbFile)

        val inspection = rollback.inspect(dbFile)
        assertThat(inspection).isEqualTo(
            RollbackInspection(
                hovorkaRowCount = 2L,
                totalApsResultRows = 6L,
                distinctAlgorithms = setOf("SMB", "HOVORKA_MPC", "AMA", "AUTO_ISF", "UNKNOWN"),
                stockCompatible = false
            )
        )

        val exportDir = File(tempDir, "backups")
        assertThat(exportDir.exists()).isFalse()
        val report = rollback.purgeHovorkaRows(dbFile, exportDir, nowMs)

        val expectedBackup = File(exportDir, "hovorka-apsresults-backup-20260304-050607.ndjson")
        assertThat(report).isEqualTo(
            RollbackReport(
                exportedFile = expectedBackup,
                purgedRowCount = 2L,
                remainingRowsCount = 4L,
                remainingAlgorithms = setOf("SMB", "AMA", "AUTO_ISF", "UNKNOWN"),
                stockCompatible = true
            )
        )
        assertThat(expectedBackup.isFile).isTrue()

        val backupRows = expectedBackup.readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }
            .map { Json.parseToJsonElement(it).jsonObject }
        assertThat(backupRows).hasSize(2)
        assertThat(backupRows[0].keys).isEqualTo(APS_COLUMNS)
        assertThat(backupRows[1].keys).isEqualTo(APS_COLUMNS)

        val parentRow = backupRows[0]
        assertThat(parentRow.getValue("id").jsonPrimitive.long).isEqualTo(parentId)
        assertThat(parentRow.getValue("version").jsonPrimitive.long).isEqualTo(3L)
        assertThat(parentRow.getValue("dateCreated").jsonPrimitive.long).isEqualTo(base + 1_999)
        assertThat(parentRow.getValue("isValid").jsonPrimitive.long).isEqualTo(1L)
        assertThat(parentRow.getValue("referenceId")).isEqualTo(JsonNull)
        assertThat(parentRow.getValue("timestamp").jsonPrimitive.long).isEqualTo(base + 2_000)
        assertThat(parentRow.getValue("utcOffset").jsonPrimitive.long).isEqualTo(3_600_000L)
        assertThat(parentRow.getValue("algorithm").jsonPrimitive.content).isEqualTo("HOVORKA_MPC")
        assertThat(parentRow.getValue("glucoseStatusJson").jsonPrimitive.content).isEqualTo("""{"glucose":123.4}""")
        assertThat(parentRow.getValue("currentTempJson").jsonPrimitive.content).isEqualTo("""{"rate":0.8}""")
        assertThat(parentRow.getValue("iobDataJson").jsonPrimitive.content).isEqualTo("""{"iob":1.5}""")
        assertThat(parentRow.getValue("profileJson").jsonPrimitive.content).isEqualTo("""{"name":"profile"}""")
        assertThat(parentRow.getValue("autosensDataJson").jsonPrimitive.content).isEqualTo("""{"ratio":1.1}""")
        assertThat(parentRow.getValue("mealDataJson").jsonPrimitive.content).isEqualTo("""{"carbs":20.0}""")
        assertThat(parentRow.getValue("resultJson").jsonPrimitive.content).isEqualTo("""{"rate":1.1}""")
        assertThat(parentRow.getValue("nightscoutSystemId").jsonPrimitive.content).isEqualTo("ns-system")
        assertThat(parentRow.getValue("nightscoutId").jsonPrimitive.content).isEqualTo("ns-id")
        assertThat(parentRow.getValue("pumpType").jsonPrimitive.content).isEqualTo("PUMP")
        assertThat(parentRow.getValue("pumpSerial").jsonPrimitive.content).isEqualTo("SER-1")
        assertThat(parentRow.getValue("temporaryId").jsonPrimitive.long).isEqualTo(10L)
        assertThat(parentRow.getValue("pumpId").jsonPrimitive.long).isEqualTo(11L)
        assertThat(parentRow.getValue("startId").jsonPrimitive.long).isEqualTo(12L)
        assertThat(parentRow.getValue("endId").jsonPrimitive.long).isEqualTo(13L)

        val childRow = backupRows[1]
        assertThat(childRow.getValue("id").jsonPrimitive.long).isEqualTo(childId)
        assertThat(childRow.getValue("version").jsonPrimitive.long).isEqualTo(2L)
        assertThat(childRow.getValue("dateCreated").jsonPrimitive.long).isEqualTo(base + 2_999)
        assertThat(childRow.getValue("isValid").jsonPrimitive.long).isEqualTo(1L)
        assertThat(childRow.getValue("referenceId").jsonPrimitive.long).isEqualTo(parentId)
        assertThat(childRow.getValue("timestamp").jsonPrimitive.long).isEqualTo(base + 3_000)
        assertThat(childRow.getValue("utcOffset").jsonPrimitive.long).isEqualTo(0L)
        assertThat(childRow.getValue("algorithm").jsonPrimitive.content).isEqualTo("HOVORKA_MPC")
        assertThat(childRow.getValue("glucoseStatusJson")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("currentTempJson")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("iobDataJson")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("profileJson")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("autosensDataJson")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("mealDataJson")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("resultJson").jsonPrimitive.content).isEqualTo("""{"rate":0.0}""")
        assertThat(childRow.getValue("nightscoutSystemId")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("nightscoutId")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("pumpType")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("pumpSerial")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("temporaryId")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("pumpId")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("startId")).isEqualTo(JsonNull)
        assertThat(childRow.getValue("endId")).isEqualTo(JsonNull)

        assertThat(rollback.inspect(dbFile)).isEqualTo(
            RollbackInspection(
                hovorkaRowCount = 0L,
                totalApsResultRows = 4L,
                distinctAlgorithms = setOf("SMB", "AMA", "AUTO_ISF", "UNKNOWN"),
                stockCompatible = true
            )
        )
        assertThat(nonHovorkaApsRows(dbFile)).isEqualTo(nonHovorkaBefore)
        assertThat(therapySnapshot(dbFile)).isEqualTo(therapyBefore)
        assertThat(withConnection(dbFile) { dumpTable(it, "apsResults") }).hasSize(4)
    }

    @Test
    fun `zero hovorka rows is a no-op and preserves existing smb rows`() {
        val dbFile = createDatabase("smb-only.db")
        val base = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        withConnection(dbFile) { connection ->
            insertApsResult(connection, timestamp = base, algorithm = "SMB")
            insertApsResult(connection, timestamp = base + 1_000, algorithm = "SMB")
        }
        val exportDir = File(tempDir, "exports").apply { assertThat(mkdirs()).isTrue() }
        val rowsBefore = withConnection(dbFile) { dumpTable(it, "apsResults") }

        assertThat(rollback.inspect(dbFile)).isEqualTo(
            RollbackInspection(0L, 2L, setOf("SMB"), true)
        )
        val report = rollback.purgeHovorkaRows(dbFile, exportDir, nowMs = base + 10_000)
        assertThat(report).isEqualTo(
            RollbackReport(
                exportedFile = null,
                purgedRowCount = 0L,
                remainingRowsCount = 2L,
                remainingAlgorithms = setOf("SMB"),
                stockCompatible = true
            )
        )
        assertThat(exportDir.listFiles()!!.toList()).isEmpty()
        assertThat(withConnection(dbFile) { dumpTable(it, "apsResults") }).isEqualTo(rowsBefore)

        val emptyDb = createDatabase("empty.db")
        assertThat(rollback.inspect(emptyDb)).isEqualTo(
            RollbackInspection(0L, 0L, emptySet(), true)
        )
        assertThat(rollback.purgeHovorkaRows(emptyDb, exportDir, nowMs = base + 10_000)).isEqualTo(
            RollbackReport(
                exportedFile = null,
                purgedRowCount = 0L,
                remainingRowsCount = 0L,
                remainingAlgorithms = emptySet(),
                stockCompatible = true
            )
        )
        assertThat(exportDir.listFiles()!!.toList()).isEmpty()
    }

    @Test
    fun `unknown non-stock row alongside hovorka is preserved and keeps stock incompatible`() {
        val dbFile = createDatabase("unknown.db")
        val base = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        val nowMs = Instant.parse("2025-12-31T23:59:59Z").toEpochMilli()
        withConnection(dbFile) { connection ->
            insertApsResult(connection, timestamp = base + 1_000, algorithm = "HOVORKA_MPC")
            insertApsResult(connection, timestamp = base + 2_000, algorithm = "SMB")
            insertApsResult(connection, timestamp = base + 3_000, algorithm = "FUTURE_ALGORITHM")
        }
        val nonHovorkaBefore = nonHovorkaApsRows(dbFile)

        assertThat(rollback.inspect(dbFile)).isEqualTo(
            RollbackInspection(
                hovorkaRowCount = 1L,
                totalApsResultRows = 3L,
                distinctAlgorithms = setOf("HOVORKA_MPC", "SMB", "FUTURE_ALGORITHM"),
                stockCompatible = false
            )
        )

        val exportDir = File(tempDir, "exports")
        val report = rollback.purgeHovorkaRows(dbFile, exportDir, nowMs)
        val expectedBackup = File(exportDir, "hovorka-apsresults-backup-20251231-235959.ndjson")
        assertThat(report).isEqualTo(
            RollbackReport(
                exportedFile = expectedBackup,
                purgedRowCount = 1L,
                remainingRowsCount = 2L,
                remainingAlgorithms = setOf("SMB", "FUTURE_ALGORITHM"),
                stockCompatible = false
            )
        )
        assertThat(expectedBackup.isFile).isTrue()
        val backupRows = expectedBackup.readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }
            .map { Json.parseToJsonElement(it).jsonObject }
        assertThat(backupRows).hasSize(1)
        assertThat(backupRows.single().getValue("algorithm").jsonPrimitive.content).isEqualTo("HOVORKA_MPC")
        assertThat(nonHovorkaApsRows(dbFile)).isEqualTo(nonHovorkaBefore)
        assertThat(rollback.inspect(dbFile)).isEqualTo(
            RollbackInspection(
                hovorkaRowCount = 0L,
                totalApsResultRows = 2L,
                distinctAlgorithms = setOf("SMB", "FUTURE_ALGORITHM"),
                stockCompatible = false
            )
        )
    }

    @Test
    fun `export directory that is a regular file fails without touching database`() {
        val dbFile = createDatabase("unwritable.db")
        val base = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        withConnection(dbFile) { connection ->
            insertApsResult(connection, timestamp = base + 1_000, algorithm = "HOVORKA_MPC")
            insertApsResult(connection, timestamp = base + 2_000, algorithm = "SMB")
        }
        val exportDir = File(tempDir, "export-is-a-file").apply { writeText("not a directory") }
        val inspectionBefore = rollback.inspect(dbFile)
        val rowsBefore = withConnection(dbFile) { dumpTable(it, "apsResults") }

        assertThrows<IOException> {
            rollback.purgeHovorkaRows(dbFile, exportDir)
        }

        assertThat(exportDir.isFile).isTrue()
        assertThat(exportDir.readText()).isEqualTo("not a directory")
        assertThat(rollback.inspect(dbFile)).isEqualTo(inspectionBefore)
        assertThat(withConnection(dbFile) { dumpTable(it, "apsResults") }).isEqualTo(rowsBefore)
        assertThat(hasBackupFiles(tempDir)).isFalse()
    }

    @Test
    fun `concurrent hovorka insert between export and delete aborts without deleting unexported row`() {
        val dbFile = createDatabase("toctou.db")
        val base = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        withConnection(dbFile) { connection ->
            insertApsResult(connection, timestamp = base + 1_000, algorithm = "SMB")
            insertApsResult(connection, timestamp = base + 2_000, algorithm = "HOVORKA_MPC")
        }
        val exportDir = File(tempDir, "toctou-exports")
        val guardedRollback = HovorkaDatabaseRollback().apply {
            beforeDeleteTransactionHook = {
                withConnection(dbFile) { concurrentConn ->
                    insertApsResult(concurrentConn, timestamp = base + 3_000, algorithm = "HOVORKA_MPC")
                }
            }
        }

        val error = assertThrows<IllegalStateException> {
            guardedRollback.purgeHovorkaRows(dbFile, exportDir, nowMs = base + 10_000)
        }
        assertThat(error).hasMessageThat().contains("unexported")

        // Transaction rolled back: both the original and concurrently inserted HOVORKA_MPC rows remain intact.
        val after = rollback.inspect(dbFile)
        assertThat(after.hovorkaRowCount).isEqualTo(2L)
        assertThat(after.totalApsResultRows).isEqualTo(3L)
        assertThat(after.stockCompatible).isFalse()
    }

    private fun createDatabase(name: String = "androidaps.db"): File {
        val dbFile = File(tempDir, name)
        withConnection(dbFile) { connection ->
            SCHEMA.forEach { sql -> connection.exec(sql) }
        }
        return dbFile
    }

    private fun <T> withConnection(dbFile: File, block: (SQLiteConnection) -> T): T {
        val connection = BundledSQLiteDriver().open(dbFile.path)
        try {
            return block(connection)
        } finally {
            connection.close()
        }
    }

    private fun SQLiteConnection.exec(sql: String) {
        val statement = prepare(sql)
        try {
            statement.step()
        } finally {
            statement.close()
        }
    }

    private fun insertApsResult(
        connection: SQLiteConnection,
        timestamp: Long,
        algorithm: String,
        version: Int = 1,
        dateCreated: Long = timestamp,
        isValid: Int = 1,
        referenceId: Long? = null,
        utcOffset: Long = 0L,
        glucoseStatusJson: String? = null,
        currentTempJson: String? = null,
        iobDataJson: String? = null,
        profileJson: String? = null,
        autosensDataJson: String? = null,
        mealDataJson: String? = null,
        resultJson: String = """{"algorithm":"$algorithm"}""",
        nightscoutSystemId: String? = null,
        nightscoutId: String? = null,
        pumpType: String? = null,
        pumpSerial: String? = null,
        temporaryId: Long? = null,
        pumpId: Long? = null,
        startId: Long? = null,
        endId: Long? = null
    ): Long {
        val statement = connection.prepare(
            """
            INSERT INTO apsResults (
                version, dateCreated, isValid, referenceId, timestamp, utcOffset, algorithm,
                glucoseStatusJson, currentTempJson, iobDataJson, profileJson, autosensDataJson,
                mealDataJson, resultJson, nightscoutSystemId, nightscoutId, pumpType, pumpSerial,
                temporaryId, pumpId, startId, endId
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()
        )
        try {
            statement.bindLong(1, version.toLong())
            statement.bindLong(2, dateCreated)
            statement.bindLong(3, isValid.toLong())
            bindNullableLong(statement, 4, referenceId)
            statement.bindLong(5, timestamp)
            statement.bindLong(6, utcOffset)
            statement.bindText(7, algorithm)
            bindNullableText(statement, 8, glucoseStatusJson)
            bindNullableText(statement, 9, currentTempJson)
            bindNullableText(statement, 10, iobDataJson)
            bindNullableText(statement, 11, profileJson)
            bindNullableText(statement, 12, autosensDataJson)
            bindNullableText(statement, 13, mealDataJson)
            statement.bindText(14, resultJson)
            bindNullableText(statement, 15, nightscoutSystemId)
            bindNullableText(statement, 16, nightscoutId)
            bindNullableText(statement, 17, pumpType)
            bindNullableText(statement, 18, pumpSerial)
            bindNullableLong(statement, 19, temporaryId)
            bindNullableLong(statement, 20, pumpId)
            bindNullableLong(statement, 21, startId)
            bindNullableLong(statement, 22, endId)
            statement.step()
        } finally {
            statement.close()
        }
        val lastId = connection.prepare("SELECT last_insert_rowid()")
        try {
            if (!lastId.step()) error("last_insert_rowid returned no row")
            return lastId.getLong(0)
        } finally {
            lastId.close()
        }
    }

    private fun insertTherapyRows(connection: SQLiteConnection) {
        connection.exec(
            """
            INSERT INTO boluses (
                version, dateCreated, isValid, referenceId, timestamp, utcOffset, amount, type, notes,
                isBasalInsulin, nightscoutSystemId, nightscoutId, pumpType, pumpSerial, temporaryId,
                pumpId, startId, endId, insulinLabel, insulinEndTime, insulinPeakTime, concentration
            ) VALUES (
                1, 1000, 1, NULL, 1000, 0, 2.5, 'NORMAL', 'test bolus', 0, NULL, NULL, NULL, NULL,
                NULL, NULL, NULL, NULL, 'NovoRapid', 1000, 500, 100.0
            )
            """.trimIndent()
        )
        connection.exec(
            """
            INSERT INTO temporaryBasals (
                version, dateCreated, isValid, referenceId, timestamp, utcOffset, type, isAbsolute,
                rate, duration, nightscoutSystemId, nightscoutId, pumpType, pumpSerial, temporaryId,
                pumpId, startId, endId
            ) VALUES (
                1, 2000, 1, NULL, 2000, 0, 'NORMAL', 1, 1.25, 30, NULL, NULL, NULL, NULL, NULL,
                NULL, NULL, NULL
            )
            """.trimIndent()
        )
        connection.exec(
            """
            INSERT INTO carbs (
                version, dateCreated, isValid, referenceId, timestamp, utcOffset, duration, amount,
                notes, nightscoutSystemId, nightscoutId, pumpType, pumpSerial, temporaryId, pumpId,
                startId, endId
            ) VALUES (
                1, 3000, 1, NULL, 3000, 0, 15, 45.0, 'lunch', NULL, NULL, NULL, NULL, NULL, NULL,
                NULL, NULL
            )
            """.trimIndent()
        )
        connection.exec(
            """
            INSERT INTO glucoseValues (
                version, dateCreated, isValid, referenceId, timestamp, utcOffset, raw, value,
                trendArrow, noise, sourceSensor, nightscoutSystemId, nightscoutId, pumpType,
                pumpSerial, temporaryId, pumpId, startId, endId
            ) VALUES (
                1, 4000, 1, NULL, 4000, 0, 119.0, 120.0, 'FLAT', 0.5, 'Libre3', NULL, NULL, NULL,
                NULL, NULL, NULL, NULL, NULL
            )
            """.trimIndent()
        )
        connection.exec(
            """
            INSERT INTO effectiveProfileSwitches (
                version, dateCreated, isValid, referenceId, timestamp, utcOffset, basalBlocks,
                isfBlocks, icBlocks, targetBlocks, glucoseUnit, originalProfileName,
                originalCustomizedName, originalTimeshift, originalPercentage, originalDuration,
                originalEnd, originalPsId, nightscoutSystemId, nightscoutId, pumpType, pumpSerial,
                temporaryId, pumpId, startId, endId, insulinLabel, insulinEndTime, insulinPeakTime,
                concentration
            ) VALUES (
                1, 5000, 1, NULL, 5000, 0, '[]', '[]', '[]', '[]', 'MGDL', 'TestProfile', '', 0,
                100, 0, 0, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, 'NovoRapid', 1000,
                500, 100.0
            )
            """.trimIndent()
        )
    }

    private fun bindNullableLong(statement: SQLiteStatement, index: Int, value: Long?) {
        if (value == null) statement.bindNull(index) else statement.bindLong(index, value)
    }

    private fun bindNullableText(statement: SQLiteStatement, index: Int, value: String?) {
        if (value == null) statement.bindNull(index) else statement.bindText(index, value)
    }

    private fun therapySnapshot(dbFile: File): Map<String, List<List<Any?>>> =
        withConnection(dbFile) { connection ->
            THERAPY_TABLES.associateWith { table -> dumpTable(connection, table) }
        }

    private fun nonHovorkaApsRows(dbFile: File): List<List<Any?>> =
        withConnection(dbFile) { connection ->
            dumpTable(connection, "apsResults", "algorithm != ?") { statement ->
                statement.bindText(1, RollbackConstants.HOVORKA_ALGORITHM)
            }
        }

    private fun dumpTable(
        connection: SQLiteConnection,
        table: String,
        whereClause: String? = null,
        bind: (SQLiteStatement) -> Unit = {}
    ): List<List<Any?>> {
        val sql = if (whereClause == null) {
            "SELECT * FROM $table ORDER BY id"
        } else {
            "SELECT * FROM $table WHERE $whereClause ORDER BY id"
        }
        val statement = connection.prepare(sql)
        try {
            bind(statement)
            val rows = mutableListOf<List<Any?>>()
            while (statement.step()) {
                rows += (0 until statement.getColumnCount()).map { column -> readValue(statement, column) }
            }
            return rows
        } finally {
            statement.close()
        }
    }

    private fun readValue(statement: SQLiteStatement, column: Int): Any? =
        when (statement.getColumnType(column)) {
            SQLITE_DATA_NULL -> null
            SQLITE_DATA_INTEGER -> statement.getLong(column)
            SQLITE_DATA_FLOAT -> statement.getDouble(column)
            SQLITE_DATA_TEXT -> statement.getText(column)
            SQLITE_DATA_BLOB -> statement.getBlob(column).toList()
            else -> error("Unexpected SQLite column type ${statement.getColumnType(column)}")
        }

    private fun hasBackupFiles(directory: File): Boolean =
        directory.walkTopDown().any { it.isFile && it.name.endsWith(".ndjson") }

    private companion object {
        val THERAPY_TABLES = listOf(
            "boluses",
            "temporaryBasals",
            "carbs",
            "glucoseValues",
            "effectiveProfileSwitches"
        )

        val APS_COLUMNS = setOf(
            "id", "version", "dateCreated", "isValid", "referenceId", "timestamp", "utcOffset",
            "algorithm", "glucoseStatusJson", "currentTempJson", "iobDataJson", "profileJson",
            "autosensDataJson", "mealDataJson", "resultJson", "nightscoutSystemId", "nightscoutId",
            "pumpType", "pumpSerial", "temporaryId", "pumpId", "startId", "endId"
        )

        val SCHEMA = listOf(
            """
            CREATE TABLE IF NOT EXISTS `apsResults` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `version` INTEGER NOT NULL,
                `dateCreated` INTEGER NOT NULL,
                `isValid` INTEGER NOT NULL,
                `referenceId` INTEGER,
                `timestamp` INTEGER NOT NULL,
                `utcOffset` INTEGER NOT NULL,
                `algorithm` TEXT NOT NULL,
                `glucoseStatusJson` TEXT,
                `currentTempJson` TEXT,
                `iobDataJson` TEXT,
                `profileJson` TEXT,
                `autosensDataJson` TEXT,
                `mealDataJson` TEXT,
                `resultJson` TEXT NOT NULL,
                `nightscoutSystemId` TEXT,
                `nightscoutId` TEXT,
                `pumpType` TEXT,
                `pumpSerial` TEXT,
                `temporaryId` INTEGER,
                `pumpId` INTEGER,
                `startId` INTEGER,
                `endId` INTEGER,
                FOREIGN KEY(`referenceId`) REFERENCES `apsResults`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS `index_apsResults_referenceId` ON `apsResults` (`referenceId`)",
            "CREATE INDEX IF NOT EXISTS `index_apsResults_timestamp` ON `apsResults` (`timestamp`)",
            """
            CREATE TABLE IF NOT EXISTS `boluses` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `version` INTEGER NOT NULL,
                `dateCreated` INTEGER NOT NULL,
                `isValid` INTEGER NOT NULL,
                `referenceId` INTEGER,
                `timestamp` INTEGER NOT NULL,
                `utcOffset` INTEGER NOT NULL,
                `amount` REAL NOT NULL,
                `type` TEXT NOT NULL,
                `notes` TEXT,
                `isBasalInsulin` INTEGER NOT NULL,
                `nightscoutSystemId` TEXT,
                `nightscoutId` TEXT,
                `pumpType` TEXT,
                `pumpSerial` TEXT,
                `temporaryId` INTEGER,
                `pumpId` INTEGER,
                `startId` INTEGER,
                `endId` INTEGER,
                `insulinLabel` TEXT NOT NULL,
                `insulinEndTime` INTEGER NOT NULL,
                `insulinPeakTime` INTEGER NOT NULL,
                `concentration` REAL NOT NULL,
                FOREIGN KEY(`referenceId`) REFERENCES `boluses`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS `carbs` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `version` INTEGER NOT NULL,
                `dateCreated` INTEGER NOT NULL,
                `isValid` INTEGER NOT NULL,
                `referenceId` INTEGER,
                `timestamp` INTEGER NOT NULL,
                `utcOffset` INTEGER NOT NULL,
                `duration` INTEGER NOT NULL,
                `amount` REAL NOT NULL,
                `notes` TEXT,
                `nightscoutSystemId` TEXT,
                `nightscoutId` TEXT,
                `pumpType` TEXT,
                `pumpSerial` TEXT,
                `temporaryId` INTEGER,
                `pumpId` INTEGER,
                `startId` INTEGER,
                `endId` INTEGER,
                FOREIGN KEY(`referenceId`) REFERENCES `carbs`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS `effectiveProfileSwitches` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `version` INTEGER NOT NULL,
                `dateCreated` INTEGER NOT NULL,
                `isValid` INTEGER NOT NULL,
                `referenceId` INTEGER,
                `timestamp` INTEGER NOT NULL,
                `utcOffset` INTEGER NOT NULL,
                `basalBlocks` TEXT NOT NULL,
                `isfBlocks` TEXT NOT NULL,
                `icBlocks` TEXT NOT NULL,
                `targetBlocks` TEXT NOT NULL,
                `glucoseUnit` TEXT NOT NULL,
                `originalProfileName` TEXT NOT NULL,
                `originalCustomizedName` TEXT NOT NULL,
                `originalTimeshift` INTEGER NOT NULL,
                `originalPercentage` INTEGER NOT NULL,
                `originalDuration` INTEGER NOT NULL,
                `originalEnd` INTEGER NOT NULL,
                `originalPsId` INTEGER,
                `nightscoutSystemId` TEXT,
                `nightscoutId` TEXT,
                `pumpType` TEXT,
                `pumpSerial` TEXT,
                `temporaryId` INTEGER,
                `pumpId` INTEGER,
                `startId` INTEGER,
                `endId` INTEGER,
                `insulinLabel` TEXT NOT NULL,
                `insulinEndTime` INTEGER NOT NULL,
                `insulinPeakTime` INTEGER NOT NULL,
                `concentration` REAL NOT NULL,
                FOREIGN KEY(`referenceId`) REFERENCES `effectiveProfileSwitches`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS `glucoseValues` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `version` INTEGER NOT NULL,
                `dateCreated` INTEGER NOT NULL,
                `isValid` INTEGER NOT NULL,
                `referenceId` INTEGER,
                `timestamp` INTEGER NOT NULL,
                `utcOffset` INTEGER NOT NULL,
                `raw` REAL,
                `value` REAL NOT NULL,
                `trendArrow` TEXT NOT NULL,
                `noise` REAL,
                `sourceSensor` TEXT NOT NULL,
                `nightscoutSystemId` TEXT,
                `nightscoutId` TEXT,
                `pumpType` TEXT,
                `pumpSerial` TEXT,
                `temporaryId` INTEGER,
                `pumpId` INTEGER,
                `startId` INTEGER,
                `endId` INTEGER,
                FOREIGN KEY(`referenceId`) REFERENCES `glucoseValues`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS `temporaryBasals` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `version` INTEGER NOT NULL,
                `dateCreated` INTEGER NOT NULL,
                `isValid` INTEGER NOT NULL,
                `referenceId` INTEGER,
                `timestamp` INTEGER NOT NULL,
                `utcOffset` INTEGER NOT NULL,
                `type` TEXT NOT NULL,
                `isAbsolute` INTEGER NOT NULL,
                `rate` REAL NOT NULL,
                `duration` INTEGER NOT NULL,
                `nightscoutSystemId` TEXT,
                `nightscoutId` TEXT,
                `pumpType` TEXT,
                `pumpSerial` TEXT,
                `temporaryId` INTEGER,
                `pumpId` INTEGER,
                `startId` INTEGER,
                `endId` INTEGER,
                FOREIGN KEY(`referenceId`) REFERENCES `temporaryBasals`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION
            )
            """.trimIndent()
        )
    }
}
