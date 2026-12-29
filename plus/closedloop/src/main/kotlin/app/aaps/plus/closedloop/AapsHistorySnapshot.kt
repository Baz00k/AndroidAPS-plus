package app.aaps.plus.closedloop

import app.aaps.plus.closedloop.core.estimator.AnnouncedCarb
import app.aaps.plus.closedloop.core.estimator.DeliveredInsulinHistory

data class AapsHistorySnapshot(
    val insulinHistory: DeliveredInsulinHistory,
    val announcedCarbs: List<AnnouncedCarb>,
    val lastBolusTimeMs: Long,
    val unknownPriorHistory: Boolean,
    val latestSiteChangeMs: Long? = null
)
