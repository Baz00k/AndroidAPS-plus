package app.aaps.plus.closedloop

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.plus.closedloop.core.estimator.DeliveredBasalSegment
import app.aaps.plus.closedloop.core.estimator.DeliveredBolus
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

internal class AapsHistoryReaderTest : TestBaseWithProfile() {

    @Mock lateinit var persistenceLayer: PersistenceLayer
    private lateinit var reader: AapsHistoryReader

    private val base: Long = Instant.parse("2024-06-01T00:00:00Z").toEpochMilli()

    @BeforeEach
    fun prepareReader() = runTest {
        whenever(persistenceLayer.getBolusesFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTemporaryBasalsActiveAt(any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getExtendedBolusesActiveAt(any())).thenReturn(emptyList())
        whenever(persistenceLayer.getExtendedBolusesStartingFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getCarbsFromTimeNotExpanded(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getTherapyEventDataFromTime(any(), eq(TE.Type.CANNULA_CHANGE), any()))
            .thenReturn(emptyList())
        whenever(persistenceLayer.getOldestBolus()).thenReturn(null)
        whenever(persistenceLayer.getOldestTemporaryBasalRecord()).thenReturn(null)
        whenever(persistenceLayer.getOldestExtendedBolusRecord()).thenReturn(null)
        whenever(persistenceLayer.getOldestEffectiveProfileSwitch()).thenReturn(null)
        whenever(persistenceLayer.getEffectiveProfileSwitchActiveAt(any())).thenReturn(null)
        whenever(persistenceLayer.getEffectiveProfileSwitchesFromTime(any(), any())).thenReturn(emptyList())
        reader = AapsHistoryReader(persistenceLayer)
    }

    private fun profileWithBasal(basal: (Long) -> Double): EffectiveProfile =
        object : EffectiveProfile by effectiveProfile {
            override fun getBasal(timestamp: Long): Double = basal(timestamp)
        }

    @Test
    fun `sub-minute tbr boundaries are preserved exactly`() = runTest {
        val nowMs = base + 2 * HOUR
        val startMs = base + 17_000L
        val endMs = base + 3 * MINUTE + 43_000L
        val tbr = TB(
            timestamp = startMs,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = true,
            rate = 2.5,
            duration = endMs - startMs
        )
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(listOf(tbr))

        val snapshot = reader.read(nowMs, profileWithBasal { 1.0 }, lookbackMinutes = 600, includeAnnouncedCarbs = false)

        assertThat(snapshot.insulinHistory.basalSegments).containsExactly(
            DeliveredBasalSegment(startMs, endMs, 2.5)
        )
    }

    @Test
    fun `provisional boluses count while invalid priming and invalid amounts do not`() = runTest {
        val nowMs = base + 2 * HOUR
        val confirmed = BS(timestamp = nowMs - 30 * MINUTE, utcOffset = 0L, amount = 1.0, type = BS.Type.NORMAL, iCfg = someICfg)
        val provisional = BS(
            timestamp = nowMs - 10 * MINUTE,
            utcOffset = 0L,
            amount = 0.5,
            type = BS.Type.SMB,
            ids = IDs(temporaryId = 7L),
            iCfg = someICfg
        )
        val invalid = BS(timestamp = nowMs - 5 * MINUTE, utcOffset = 0L, amount = 2.0, type = BS.Type.NORMAL, isValid = false, iCfg = someICfg)
        val priming = BS(timestamp = nowMs - 4 * MINUTE, utcOffset = 0L, amount = 3.0, type = BS.Type.PRIMING, iCfg = someICfg)
        val zero = BS(timestamp = nowMs - 3 * MINUTE, utcOffset = 0L, amount = 0.0, type = BS.Type.NORMAL, iCfg = someICfg)
        val negative = BS(timestamp = nowMs - 2 * MINUTE, utcOffset = 0L, amount = -1.0, type = BS.Type.NORMAL, iCfg = someICfg)
        val nan = BS(timestamp = nowMs - MINUTE, utcOffset = 0L, amount = Double.NaN, type = BS.Type.NORMAL, iCfg = someICfg)
        val farFuture = BS(timestamp = nowMs + 30 * MINUTE, utcOffset = 0L, amount = 4.0, type = BS.Type.NORMAL, iCfg = someICfg)
        whenever(persistenceLayer.getBolusesFromTime(any(), any())).thenReturn(
            listOf(priming, provisional, invalid, confirmed, zero, negative, nan, farFuture)
        )

        val snapshot = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false)

        assertThat(snapshot.insulinHistory.boluses).containsExactly(
            DeliveredBolus(confirmed.timestamp, 1.0, isSmb = false),
            DeliveredBolus(provisional.timestamp, 0.5, isSmb = true)
        ).inOrder()
        assertThat(snapshot.lastBolusTimeMs).isEqualTo(provisional.timestamp)
    }

    @Test
    fun `boluses slightly ahead of now are clamped while far future boluses are dropped`() = runTest {
        val nowMs = base + 2 * HOUR
        val slightlyAhead = BS(timestamp = nowMs + 15 * MINUTE, utcOffset = 0L, amount = 1.2, type = BS.Type.NORMAL, iCfg = someICfg)
        val tooFarAhead = BS(timestamp = nowMs + 16 * MINUTE, utcOffset = 0L, amount = 3.0, type = BS.Type.NORMAL, iCfg = someICfg)
        whenever(persistenceLayer.getBolusesFromTime(any(), any())).thenReturn(listOf(slightlyAhead, tooFarAhead))

        val snapshot = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false)

        assertThat(snapshot.insulinHistory.boluses).containsExactly(DeliveredBolus(nowMs, 1.2, isSmb = false))
        assertThat(snapshot.lastBolusTimeMs).isEqualTo(nowMs)
    }

    @Test
    fun `zero maxFutureSkewMs excludes post-decision boluses and temp basals stamped after nowMs`() = runTest {
        val nowMs = base + 2 * HOUR
        val priorBolus = BS(timestamp = nowMs - 10 * MINUTE, utcOffset = 0L, amount = 0.8, type = BS.Type.SMB, iCfg = someICfg)
        val postDecisionSmb = BS(timestamp = nowMs + 500L, utcOffset = 0L, amount = 0.35, type = BS.Type.SMB, iCfg = someICfg)
        val postDecisionTbr = TB(
            timestamp = nowMs + 500L,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = true,
            rate = 2.5,
            duration = 30 * MINUTE
        )
        whenever(persistenceLayer.getBolusesFromTime(any(), any())).thenReturn(listOf(priorBolus, postDecisionSmb))
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(listOf(postDecisionTbr))

        val snapshot = reader.read(
            nowMs = nowMs,
            profile = profileWithBasal { 1.0 },
            lookbackMinutes = 600,
            includeAnnouncedCarbs = false,
            maxFutureSkewMs = 0L
        )

        assertThat(snapshot.insulinHistory.boluses).containsExactly(
            DeliveredBolus(priorBolus.timestamp, 0.8, isSmb = true)
        )
        assertThat(snapshot.lastBolusTimeMs).isEqualTo(priorBolus.timestamp)
        assertThat(snapshot.insulinHistory.basalSegments).isEmpty()
    }

    @Test
    fun `emulating extended bolus is counted once and deduplicates fake extended tbr`() = runTest {
        val nowMs = base + 2 * HOUR
        val startMs = nowMs - 60 * MINUTE
        val durationMs = 30 * MINUTE
        val emulating = EB(timestamp = startMs, utcOffset = 0L, duration = durationMs, amount = 1.5, isEmulatingTempBasal = true)
        val fakeExtended = TB(
            timestamp = startMs,
            utcOffset = 0L,
            type = TB.Type.FAKE_EXTENDED,
            isAbsolute = true,
            rate = 4.0,
            duration = durationMs
        )
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(listOf(fakeExtended))
        whenever(persistenceLayer.getExtendedBolusesStartingFromTime(any(), any())).thenReturn(listOf(emulating))

        val snapshot = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false)

        assertThat(snapshot.insulinHistory.basalSegments).containsExactly(
            DeliveredBasalSegment(startMs, startMs + durationMs, 4.0)
        )
    }

    @Test
    fun `normal extended bolus adds to scheduled basal and active tbr`() = runTest {
        val nowMs = base + 2 * HOUR
        val tbrStart = nowMs - 60 * MINUTE
        val tbr = TB(
            timestamp = tbrStart,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = true,
            rate = 0.5,
            duration = 60 * MINUTE
        )
        val scheduledEbStart = tbrStart + 10 * MINUTE
        val scheduledEb = EB(
            timestamp = scheduledEbStart,
            utcOffset = 0L,
            duration = 20 * MINUTE,
            amount = 1.0,
            isEmulatingTempBasal = false
        )
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(listOf(tbr))
        whenever(persistenceLayer.getExtendedBolusesStartingFromTime(any(), any())).thenReturn(listOf(scheduledEb))

        val withTbr = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false)

        val tbrEbStart = tbrStart + 10 * MINUTE
        assertThat(withTbr.insulinHistory.basalSegments).containsExactly(
            DeliveredBasalSegment(tbrStart, tbrEbStart, 0.5),
            DeliveredBasalSegment(tbrEbStart, tbrEbStart + 20 * MINUTE, 3.5),
            DeliveredBasalSegment(tbrEbStart + 20 * MINUTE, tbrStart + 60 * MINUTE, 0.5)
        ).inOrder()

        val ebStart = nowMs - 30 * MINUTE
        val normalEb = EB(
            timestamp = ebStart,
            utcOffset = 0L,
            duration = 30 * MINUTE,
            amount = 0.5,
            isEmulatingTempBasal = false
        )
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(emptyList())
        whenever(persistenceLayer.getExtendedBolusesStartingFromTime(any(), any())).thenReturn(listOf(normalEb))

        val onScheduled = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false)

        assertThat(onScheduled.insulinHistory.basalSegments).containsExactly(
            DeliveredBasalSegment(ebStart, ebStart + 30 * MINUTE, 2.0)
        )
    }

    @Test
    fun `percent tbr splits at a diurnal scheduled basal change`() = runTest {
        val nowMs = base + 2 * HOUR
        val startMs = base + 45 * MINUTE + 20_000L
        val endMs = base + HOUR + 15 * MINUTE + 10_000L
        val boundaryMs = base + HOUR
        val tbr = TB(
            timestamp = startMs,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = false,
            rate = 200.0,
            duration = endMs - startMs
        )
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(listOf(tbr))
        val profile = profileWithBasal { t -> if (t < boundaryMs) 1.0 else 1.5 }

        val snapshot = reader.read(nowMs, profile, 600, false)

        assertThat(snapshot.insulinHistory.basalSegments).containsExactly(
            DeliveredBasalSegment(startMs, boundaryMs, 2.0),
            DeliveredBasalSegment(boundaryMs, endMs, 3.0)
        ).inOrder()
        assertThat(snapshot.insulinHistory.scheduledBasalLookup(base + 30 * MINUTE)).isWithin(1e-9).of(1.0)
        assertThat(snapshot.insulinHistory.scheduledBasalLookup(base + 90 * MINUTE)).isWithin(1e-9).of(1.5)
    }

    @Test
    fun `emulating extended bolus splits at a diurnal scheduled basal change`() = runTest {
        val nowMs = base + 2 * HOUR
        val startMs = base + 45 * MINUTE + 10_000L
        val endMs = base + HOUR + 15 * MINUTE + 10_000L
        val boundaryMs = base + HOUR
        val emulating = EB(
            timestamp = startMs,
            utcOffset = 0L,
            duration = endMs - startMs,
            amount = 1.0,
            isEmulatingTempBasal = true
        )
        whenever(persistenceLayer.getExtendedBolusesStartingFromTime(any(), any())).thenReturn(listOf(emulating))
        val profile = profileWithBasal { t -> if (t < boundaryMs) 1.0 else 1.5 }

        val snapshot = reader.read(nowMs, profile, 600, false)

        assertThat(snapshot.insulinHistory.basalSegments).containsExactly(
            DeliveredBasalSegment(startMs, boundaryMs, 3.0),
            DeliveredBasalSegment(boundaryMs, endMs, 3.5)
        ).inOrder()
    }

    @Test
    fun `tbr active before lookback starts is captured and clamped to lookback start`() = runTest {
        val nowMs = base + 2 * HOUR
        val lookbackMinutes = 60
        val lookbackStartMs = nowMs - (lookbackMinutes.toLong() + 30L) * MINUTE
        val tbr = TB(
            timestamp = base,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = true,
            rate = 0.7,
            duration = 120 * MINUTE
        )
        whenever(persistenceLayer.getTemporaryBasalsActiveAt(eq(lookbackStartMs))).thenReturn(listOf(tbr))

        val snapshot = reader.read(nowMs, profileWithBasal { 1.0 }, lookbackMinutes, false)

        assertThat(snapshot.insulinHistory.basalSegments).containsExactly(
            DeliveredBasalSegment(lookbackStartMs, nowMs, 0.7)
        )
    }

    @Test
    fun `extended carbs are sliced causally up to now and can be excluded`() = runTest {
        val nowMs = base + 2 * HOUR
        val carbStart = nowMs - 15 * MINUTE
        val carb = CA(timestamp = carbStart, utcOffset = 0L, duration = 60 * MINUTE, amount = 60.0)
        whenever(persistenceLayer.getCarbsFromTimeNotExpanded(any(), any())).thenReturn(listOf(carb))

        val included = reader.read(nowMs, profileWithBasal { 1.0 }, 600, includeAnnouncedCarbs = true)

        assertThat(included.announcedCarbs.map { it.timeMs }).containsExactly(
            nowMs - 15 * MINUTE,
            nowMs - 10 * MINUTE,
            nowMs - 5 * MINUTE
        ).inOrder()
        included.announcedCarbs.forEach { assertThat(it.grams).isWithin(1e-9).of(5.0) }
        assertThat(included.announcedCarbs.sumOf { it.grams }).isWithin(1e-9).of(15.0)

        val excluded = reader.read(nowMs, profileWithBasal { 1.0 }, 600, includeAnnouncedCarbs = false)
        assertThat(excluded.announcedCarbs).isEmpty()
    }

    @Test
    fun `oldest db record sets history start and unknown prior history`() = runTest {
        val nowMs = base + 2 * HOUR
        val oldestBolus = BS(timestamp = nowMs - 120 * MINUTE, utcOffset = 0L, amount = 1.0, type = BS.Type.NORMAL, iCfg = someICfg)
        val oldestEb = EB(timestamp = nowMs - 240 * MINUTE, utcOffset = 0L, duration = 30 * MINUTE, amount = 0.5)
        whenever(persistenceLayer.getOldestBolus()).thenReturn(oldestBolus)
        whenever(persistenceLayer.getOldestExtendedBolusRecord()).thenReturn(oldestEb)

        val snapshot = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false)

        assertThat(snapshot.insulinHistory.historyStartMs).isEqualTo(nowMs - 240 * MINUTE)
        assertThat(snapshot.unknownPriorHistory).isTrue()

        whenever(persistenceLayer.getOldestBolus()).thenReturn(null)
        whenever(persistenceLayer.getOldestExtendedBolusRecord()).thenReturn(null)
        val empty = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false)

        assertThat(empty.insulinHistory.historyStartMs).isEqualTo(nowMs)
        assertThat(empty.unknownPriorHistory).isTrue()
    }

    @Test
    fun `historical profile switches split percent tbr and update scheduled basal lookup`() = runTest {
        val nowMs = base + 3 * HOUR
        val switchTime = base + 2 * HOUR
        val eps150 = effectiveProfileSwitch.copy(
            timestamp = base,
            basalBlocks = effectiveProfileSwitch.basalBlocks.map { it.copy(amount = 1.5) },
            originalPercentage = 150
        )
        val eps100 = effectiveProfileSwitch.copy(
            timestamp = switchTime,
            basalBlocks = effectiveProfileSwitch.basalBlocks.map { it.copy(amount = 1.0) },
            originalPercentage = 100
        )
        val tbrStart = switchTime - 20 * MINUTE
        val tbrEnd = switchTime + 20 * MINUTE
        val percentTbr = TB(
            timestamp = tbrStart,
            utcOffset = 0L,
            type = TB.Type.NORMAL,
            isAbsolute = false,
            rate = 200.0,
            duration = tbrEnd - tbrStart
        )
        whenever(persistenceLayer.getEffectiveProfileSwitchActiveAt(any())).thenReturn(eps150)
        whenever(persistenceLayer.getEffectiveProfileSwitchesFromTime(any(), any())).thenReturn(listOf(eps100))
        whenever(persistenceLayer.getTemporaryBasalsStartingFromTime(any(), any())).thenReturn(listOf(percentTbr))

        val snapshot = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false)

        assertThat(snapshot.insulinHistory.basalSegments).containsExactly(
            DeliveredBasalSegment(tbrStart, switchTime, 3.0),
            DeliveredBasalSegment(switchTime, tbrEnd, 2.0)
        ).inOrder()
        assertThat(snapshot.insulinHistory.scheduledBasalLookup(switchTime - 30 * MINUTE)).isWithin(1e-9).of(1.5)
        assertThat(snapshot.insulinHistory.scheduledBasalLookup(switchTime + 30 * MINUTE)).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `latest valid cannula change within skew window is reported while invalid and far-future events are ignored`() = runTest {
        val nowMs = base + 3 * HOUR
        val olderSiteChange = TE(
            timestamp = nowMs - 90 * MINUTE,
            type = TE.Type.CANNULA_CHANGE,
            glucoseUnit = GlucoseUnit.MGDL
        )
        val latestValid = TE(
            timestamp = nowMs - 15 * MINUTE,
            type = TE.Type.CANNULA_CHANGE,
            glucoseUnit = GlucoseUnit.MGDL
        )
        val invalidNewer = TE(
            timestamp = nowMs - 5 * MINUTE,
            isValid = false,
            type = TE.Type.CANNULA_CHANGE,
            glucoseUnit = GlucoseUnit.MGDL
        )
        val wrongType = TE(
            timestamp = nowMs - 2 * MINUTE,
            type = TE.Type.INSULIN_CHANGE,
            glucoseUnit = GlucoseUnit.MGDL
        )
        val farFuture = TE(
            timestamp = nowMs + 30 * MINUTE,
            type = TE.Type.CANNULA_CHANGE,
            glucoseUnit = GlucoseUnit.MGDL
        )
        val postDecision = TE(
            timestamp = nowMs + 500L,
            type = TE.Type.CANNULA_CHANGE,
            glucoseUnit = GlucoseUnit.MGDL
        )
        whenever(persistenceLayer.getTherapyEventDataFromTime(any(), eq(TE.Type.CANNULA_CHANGE), eq(false)))
            .thenReturn(listOf(farFuture, postDecision, wrongType, invalidNewer, latestValid, olderSiteChange))

        val liveSnapshot = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false)
        assertThat(liveSnapshot.latestSiteChangeMs).isEqualTo(postDecision.timestamp)

        val shadowSnapshot = reader.read(nowMs, profileWithBasal { 1.0 }, 600, false, maxFutureSkewMs = 0L)
        assertThat(shadowSnapshot.latestSiteChangeMs).isEqualTo(latestValid.timestamp)
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
    }
}
