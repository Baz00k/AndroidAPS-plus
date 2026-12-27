package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.data.Block
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.DAY
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.HOUR
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.MINUTE
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.NOW
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.changed
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.oneCycle
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.schedule
import app.aaps.plus.closedloop.sim.replay.HandMadeHistory.target
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class HistoricalDatasetTest {

    @Test
    fun `a replaced temporary target does not come back when its successor ends`() {
        val dataset = oneCycle().changed(
            tempTargets = listOf(target(NOW, 140.0, 120), target(NOW + 30 * MINUTE, 80.0, 30), target(NOW + 40 * MINUTE, 90.0, 60).copy(isValid = false))
        )
        fun active(minutes: Int) = dataset.usableTempTargets.filter { it.timestamp <= NOW + minutes * MINUTE && it.end > NOW + minutes * MINUTE }.map { it.lowTarget }
        assertThat(active(20)).containsExactly(140.0)
        assertThat(active(45)).containsExactly(80.0)
        assertThat(active(70)).isEmpty()
    }

    @Test
    fun `a profile document from after the window starts is named as a guess`() {
        fun detail(documentStart: Long) =
            DatasetAuditor.audit(oneCycle().changed(staticProfiles = listOf(DatedProfile(documentStart, schedule(Block(DAY, 1.0)))))).gaps(DataGapKind.STATIC_PROFILE_FALLBACK).single().detail
        assertThat(detail(NOW + 30 * DAY)).contains("2024-07-15T12:00:00Z")
        assertThat(detail(NOW - DAY)).doesNotContain("starts only at")
    }

    @Test
    fun `an empty range has no days, and a span of no days is refused`() {
        assertThat(LocalDays.split(NOW, NOW, "UTC")).isEmpty()
        assertThat(LocalDays.split(NOW, NOW - HOUR, "UTC")).isEmpty()
        assertThrows<IllegalArgumentException> { LocalDays.split(NOW, NOW + DAY, "UTC", daysPerSpan = 0) }
    }

    @Test
    fun `a target that is no number is never used`() {
        val broken = listOf(Double.NaN to 100.0, 100.0 to Double.POSITIVE_INFINITY, 0.0 to 100.0, 120.0 to 100.0)
            .mapIndexed { i, (low, high) -> target(NOW + i * MINUTE, 100.0, 1).copy(lowTarget = low, highTarget = high) }
        val good = target(NOW + 10 * MINUTE, 90.0, 5)
        assertThat(oneCycle().changed(tempTargets = broken + good).usableTempTargets).containsExactly(good)
    }
}
