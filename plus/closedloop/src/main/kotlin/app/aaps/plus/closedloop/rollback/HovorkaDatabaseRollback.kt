package app.aaps.plus.closedloop.rollback

import androidx.annotation.VisibleForTesting
import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLITE_DATA_TEXT
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class HovorkaDatabaseRollback(
    private val driver: SQLiteDriver = BundledSQLiteDriver()
) {

    @VisibleForTesting
    internal var beforeDeleteTransactionHook: (() -> Unit)? = null

    private data class ExportedRows(val file: File, val ids: Set<Long>)

    fun inspect(dbFile: File): RollbackInspection {
        require(dbFile.isFile) { "No such database file: $dbFile" }
        val connection = driver.open(dbFile.path)
        try {
            connection.exec("PRAGMA busy_timeout = 5000")
            val hovorkaRowCount = connection.countHovorkaRows()
            val totalApsResultRows = connection.queryLong("SELECT COUNT(*) FROM apsResults")
            val distinctAlgorithms = connection.distinctAlgorithms()
            return RollbackInspection(
                hovorkaRowCount = hovorkaRowCount,
                totalApsResultRows = totalApsResultRows,
                distinctAlgorithms = distinctAlgorithms,
                stockCompatible = hovorkaRowCount == 0L &&
                    distinctAlgorithms.all { it in RollbackConstants.STOCK_AAPS_ALGORITHMS }
            )
        } finally {
            connection.close()
        }
    }

    fun purgeHovorkaRows(
        dbFile: File,
        exportDir: File,
        nowMs: Long = System.currentTimeMillis()
    ): RollbackReport {
        require(dbFile.isFile) { "No such database file: $dbFile" }
        val connection = driver.open(dbFile.path)
        try {
            connection.exec("PRAGMA busy_timeout = 5000")
            connection.exec("PRAGMA foreign_keys = ON")
            val expectedCount = connection.countHovorkaRows()
            if (expectedCount == 0L) {
                val remainingRowsCount = connection.queryLong("SELECT COUNT(*) FROM apsResults")
                val remainingAlgorithms = connection.distinctAlgorithms()
                return RollbackReport(
                    exportedFile = null,
                    purgedRowCount = 0L,
                    remainingRowsCount = remainingRowsCount,
                    remainingAlgorithms = remainingAlgorithms,
                    stockCompatible = remainingAlgorithms.all { it in RollbackConstants.STOCK_AAPS_ALGORITHMS }
                )
            }

            ensureExportDirectory(exportDir)
            val exported = exportHovorkaRows(connection, exportDir, expectedCount, nowMs)
            beforeDeleteTransactionHook?.invoke()

            connection.exec("BEGIN IMMEDIATE")
            try {
                val currentIds = connection.hovorkaRowIds()
                if (currentIds != exported.ids) {
                    throw IllegalStateException(
                        "Hovorka MPC entries changed during rollback export (unexported entries detected). Disable Hovorka MPC and retry."
                    )
                }
                connection.execBound(
                    "UPDATE apsResults SET referenceId = NULL WHERE referenceId IN (SELECT id FROM apsResults WHERE algorithm = ?)",
                    RollbackConstants.HOVORKA_ALGORITHM
                )
                connection.execBound(
                    "DELETE FROM apsResults WHERE algorithm = ?",
                    RollbackConstants.HOVORKA_ALGORITHM
                )
                val purgedRowCount = connection.queryLong("SELECT changes()")
                val remainingHovorka = connection.countHovorkaRows()
                check(remainingHovorka == 0L) { "Hovorka MPC entries remain after delete: $remainingHovorka" }
                val remainingRowsCount = connection.queryLong("SELECT COUNT(*) FROM apsResults")
                val remainingAlgorithms = connection.distinctAlgorithms()
                connection.exec("COMMIT")
                runCatching { connection.exec("PRAGMA wal_checkpoint(PASSIVE)") }
                return RollbackReport(
                    exportedFile = exported.file,
                    purgedRowCount = purgedRowCount,
                    remainingRowsCount = remainingRowsCount,
                    remainingAlgorithms = remainingAlgorithms,
                    stockCompatible = remainingAlgorithms.all { it in RollbackConstants.STOCK_AAPS_ALGORITHMS }
                )
            } catch (t: Throwable) {
                try {
                    connection.exec("ROLLBACK")
                } catch (rollback: Throwable) {
                    t.addSuppressed(rollback)
                }
                throw t
            }
        } finally {
            connection.close()
        }
    }

    private fun ensureExportDirectory(exportDir: File) {
        if (exportDir.exists()) {
            if (!exportDir.isDirectory) throw IOException("Export path is not a directory: $exportDir")
            return
        }
        if (!exportDir.mkdirs() && !exportDir.isDirectory) {
            throw IOException("Cannot create export directory: $exportDir")
        }
    }

    private fun exportHovorkaRows(
        connection: SQLiteConnection,
        exportDir: File,
        expectedCount: Long,
        nowMs: Long
    ): ExportedRows {
        val tempFile = Files.createTempFile(exportDir.toPath(), ".hovorka-apsresults-", ".tmp").toFile()
        try {
            val exportedIds = linkedSetOf<Long>()
            var exportedLines = 0L
            val statement = connection.prepare(
                "SELECT * FROM apsResults WHERE algorithm = ? ORDER BY timestamp ASC, id ASC"
            )
            try {
                statement.bindText(1, RollbackConstants.HOVORKA_ALGORITHM)
                val output = FileOutputStream(tempFile)
                try {
                    val writer = output.bufferedWriter(Charsets.UTF_8)
                    while (statement.step()) {
                        val row = buildJsonObject {
                            for (column in 0 until statement.getColumnCount()) {
                                val name = statement.getColumnName(column)
                                when (statement.getColumnType(column)) {
                                    SQLITE_DATA_NULL -> put(name, JsonNull)
                                    SQLITE_DATA_INTEGER -> {
                                        val value = statement.getLong(column)
                                        if (name == "id") exportedIds += value
                                        put(name, value)
                                    }
                                    SQLITE_DATA_FLOAT -> put(name, statement.getDouble(column))
                                    SQLITE_DATA_TEXT -> put(name, statement.getText(column))
                                    SQLITE_DATA_BLOB -> put(
                                        name,
                                        Base64.getEncoder().encodeToString(statement.getBlob(column))
                                    )
                                    else -> throw IllegalStateException(
                                        "Unsupported SQLite column type ${statement.getColumnType(column)} for $name"
                                    )
                                }
                            }
                        }
                        writer.write(Json.encodeToString(JsonObject.serializer(), row))
                        writer.write("\n")
                        exportedLines++
                    }
                    writer.flush()
                    output.fd.sync()
                } finally {
                    output.close()
                }
            } finally {
                statement.close()
            }
            check(exportedLines == expectedCount && exportedIds.size.toLong() == expectedCount) {
                "Exported $exportedLines Hovorka MPC entries (${exportedIds.size} ids) but expected $expectedCount"
            }
            val finalFile = nextBackupFile(exportDir, nowMs)
            moveAtomically(tempFile, finalFile)
            return ExportedRows(finalFile, exportedIds)
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    private fun nextBackupFile(exportDir: File, nowMs: Long): File {
        val stamp = BACKUP_TIMESTAMP_FORMAT.format(Instant.ofEpochMilli(nowMs))
        val baseName = "hovorka-apsresults-backup-$stamp"
        var index = 0
        while (true) {
            val suffix = if (index == 0) "" else "-$index"
            val candidate = File(exportDir, "$baseName$suffix.ndjson")
            if (!candidate.exists()) return candidate
            index++
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath())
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

    private fun SQLiteConnection.execBound(sql: String, argument: String) {
        val statement = prepare(sql)
        try {
            statement.bindText(1, argument)
            statement.step()
        } finally {
            statement.close()
        }
    }

    private fun SQLiteConnection.queryLong(sql: String): Long {
        val statement = prepare(sql)
        try {
            return if (statement.step()) statement.getLong(0) else 0L
        } finally {
            statement.close()
        }
    }

    private fun SQLiteConnection.countHovorkaRows(): Long {
        val statement = prepare("SELECT COUNT(*) FROM apsResults WHERE algorithm = ?")
        try {
            statement.bindText(1, RollbackConstants.HOVORKA_ALGORITHM)
            return if (statement.step()) statement.getLong(0) else 0L
        } finally {
            statement.close()
        }
    }

    private fun SQLiteConnection.hovorkaRowIds(): Set<Long> {
        val statement = prepare("SELECT id FROM apsResults WHERE algorithm = ?")
        try {
            statement.bindText(1, RollbackConstants.HOVORKA_ALGORITHM)
            val ids = linkedSetOf<Long>()
            while (statement.step()) ids += statement.getLong(0)
            return ids
        } finally {
            statement.close()
        }
    }

    private fun SQLiteConnection.distinctAlgorithms(): Set<String> {
        val statement = prepare("SELECT DISTINCT algorithm FROM apsResults")
        try {
            val algorithms = linkedSetOf<String>()
            while (statement.step()) algorithms += statement.getText(0)
            return algorithms
        } finally {
            statement.close()
        }
    }

    private companion object {
        val BACKUP_TIMESTAMP_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT).withZone(ZoneOffset.UTC)
    }
}
