package app.aaps.plus.closedloop

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class SiteChangeTrackerTest {

    @Test
    fun ignoresInitialEventAndFiresOncePerNewSiteChange() {
        val tracker = SiteChangeTracker(lookbackMs = 60_000L)
        val t0 = 1_000_000L

        assertThat(tracker.observe(latestSiteChangeMs = t0 - 10_000L, nowMs = t0)).isFalse()
        assertThat(tracker.observe(latestSiteChangeMs = t0 - 10_000L, nowMs = t0 + 5_000L)).isFalse()
        assertThat(tracker.observe(latestSiteChangeMs = t0 + 5_000L, nowMs = t0 + 10_000L)).isTrue()
        assertThat(tracker.observe(latestSiteChangeMs = t0 + 5_000L, nowMs = t0 + 15_000L)).isFalse()
    }

    @Test
    fun lowersWatermarkWhenPriorEventDeletedOrAgesOutOfLookback() {
        val tracker = SiteChangeTracker(lookbackMs = 60_000L)
        val t0 = 1_000_000L

        assertThat(tracker.observe(latestSiteChangeMs = t0, nowMs = t0)).isFalse()
        assertThat(tracker.observe(latestSiteChangeMs = null, nowMs = t0 + 20_000L)).isFalse()
        assertThat(tracker.observe(latestSiteChangeMs = t0 - 10_000L, nowMs = t0 + 25_000L)).isTrue()
    }

    @Test
    fun resetRestoresInitialWatermarkBehavior() {
        val tracker = SiteChangeTracker(lookbackMs = 60_000L)
        val t0 = 1_000_000L

        assertThat(tracker.observe(latestSiteChangeMs = null, nowMs = t0)).isFalse()
        assertThat(tracker.observe(latestSiteChangeMs = t0 + 1_000L, nowMs = t0 + 2_000L)).isTrue()
        tracker.reset()
        assertThat(tracker.observe(latestSiteChangeMs = t0 + 1_000L, nowMs = t0 + 5_000L)).isFalse()
    }
}
