package app.aaps.plus.closedloop.rollback

import java.io.File

data class RollbackInspection(
    val hovorkaRowCount: Long,
    val totalApsResultRows: Long,
    val distinctAlgorithms: Set<String>,
    val stockCompatible: Boolean
)

data class RollbackReport(
    val exportedFile: File?,
    val purgedRowCount: Long,
    val remainingRowsCount: Long,
    val remainingAlgorithms: Set<String>,
    val stockCompatible: Boolean
)

object RollbackConstants {

    const val HOVORKA_ALGORITHM = "HOVORKA_MPC"
    val STOCK_AAPS_ALGORITHMS: Set<String> = setOf("UNKNOWN", "AMA", "SMB", "AUTO_ISF")
}
