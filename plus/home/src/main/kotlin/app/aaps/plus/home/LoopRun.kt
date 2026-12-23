package app.aaps.plus.home

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.Loop

internal fun isLate(runAt: Long, now: Long): Boolean = now - runAt > T.mins(Constants.OLD_BG_MINUTES).msecs()

/** Upstream keeps the last run until the next one, however long that takes. What a late one asked for no longer holds. */
internal fun Loop.currentRun(now: Long): Loop.LastRun? = lastRun?.takeUnless { isLate(it.lastAPSRun, now) }
