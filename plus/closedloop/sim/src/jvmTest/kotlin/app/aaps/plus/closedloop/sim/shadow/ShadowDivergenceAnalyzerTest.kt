package app.aaps.plus.closedloop.sim.shadow

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ShadowDivergenceAnalyzerTest {

    private fun analyze(vararg records: ShadowCycleRecord, topN: Int = 20) = ShadowDivergenceAnalyzer(topN).also { records.forEach(it::add) }.report()

    @Test
    fun `cycles are counted by what became of the shadow, and only usable ones are compared`() {
        val report = analyze(
            record(0),
            record(1, shadow = shadow(rate = 5.0).copy(valid = false, limitingFactor = "INVALID_INPUT")),
            record(2, shadow = shadow(rate = 5.0).copy(valid = false, timedOut = true)),
            record(3, shadow = shadow(rate = 5.0).copy(valid = false, error = "boom")),
            record(4, shadow = shadow(rate = 5.0).copy(timedOut = true, error = "late")),
            record(5, live = live(rate = 5.0).copy(valid = false)),
            record(288)
        )
        assertThat(report.totalCycles).isEqualTo(7)
        assertThat(report.validShadowCycles).isEqualTo(3)
        assertThat(report.timeouts).isEqualTo(2)
        assertThat(report.errors).isEqualTo(2)
        assertThat(report.otherInvalidCycles).isEqualTo(1)
        assertThat(report.comparedCycles).isEqualTo(2)
        assertThat(report.basal.agreeing).isEqualTo(2)
        assertThat(report.largestDivergences).isEmpty()
        assertThat(report.spanDays).isWithin(1e-9).of(1.0)
    }

    @Test
    fun `latency covers every cycle that logged one, timeouts included`() {
        val records = (1..20).map {
            record(it, shadow = shadow().copy(solverLatencyMs = it.toDouble(), wallClockMs = 10.0 * it, timedOut = it == 20))
        } + record(21)
        val report = analyze(*records.toTypedArray())
        assertThat(report.solverLatency.samples).isEqualTo(20)
        assertThat(report.solverLatency.p50Ms).isWithin(0.011).of(10.0)
        assertThat(report.solverLatency.p95Ms).isWithin(0.02).of(19.0)
        assertThat(report.solverLatency.maxMs).isEqualTo(20.0)
        assertThat(report.wallClock.p95Ms).isWithin(0.2).of(190.0)
        assertThat(report.wallClock.maxMs).isEqualTo(200.0)
    }

    @Test
    fun `basal deltas are shadow minus live and agree up to a tenth of a unit`() {
        val basal = analyze(
            record(0, live(1.0), shadow(1.1)), // 1.1 - 1.0 is above 0.1 in binary
            record(1, live(1.0), shadow(0.9)),
            record(2, live(1.0), shadow(1.15)),
            record(3, live(2.0), shadow(1.0))
        ).basal
        assertThat(basal.cycles).isEqualTo(4)
        assertThat(basal.agreeing).isEqualTo(2)
        assertThat(basal.meanAbsDeltaUph).isWithin(1e-9).of((0.1 + 0.1 + 0.15 + 1.0) / 4)
        assertThat(basal.meanDeltaUph).isWithin(1e-9).of((0.1 - 0.1 + 0.15 - 1.0) / 4)
        assertThat(basal.p95AbsDeltaUph).isWithin(0.0011).of(1.0)
        assertThat(basal.reconstructedCycles).isEqualTo(0)
    }

    @Test
    fun `a decision that changes nothing continues the live temporary basal until it ends`() {
        val report = analyze(
            record(0, live(3.0, 30), shadow(3.0)),
            record(1, live(null), shadow(3.0)),  // 25 min of it are left
            record(5, live(null), shadow(null)),
            record(6, live(null), shadow(1.0)),  // it has ended, and the schedule holds
            scheduledTopUp()
        )
        assertThat(report.basal.cycles).isEqualTo(5)
        assertThat(report.basal.agreeing).isEqualTo(5)
        assertThat(report.basal.reconstructedCycles).isEqualTo(3)
        // 3 U/h for 30 min against 3 U/h for 25 min and 1 U/h for 5 min.
        val divergence = report.largestDivergences.single()
        assertThat(divergence.record.timestampMs).isEqualTo(START + 5 * MINUTE)
        assertThat(divergence.netUnits).isWithin(1e-9).of(3.0 * 5 / 60 - 1.0 * 5 / 60)
    }

    private fun scheduledTopUp() = record(7, live(1.0), shadow(rate = 0.0, minutes = 0)) // cancels to the schedule of 1 U/h

    @Test
    fun `the shadow's own command does not run, so the next one does not continue it`() {
        val report = analyze(record(0, live(1.0), shadow(4.0)), record(1, live(null), shadow(null)))
        assertThat(report.largestDivergences.map { it.record.timestampMs }).containsExactly(START)
    }

    @Test
    fun `a basal nobody can know is left out`() {
        val report = analyze(
            record(0, live(null), shadow(2.0), scheduled = null),
            record(1, live(1.0, 15), shadow(1.0), scheduled = null),
            record(2, live(1.0), shadow(1.5), scheduled = null)
        )
        assertThat(report.basal.unknownCycles).isEqualTo(2)
        assertThat(report.basal.cycles).isEqualTo(1)
        assertThat(report.smb.cycles).isEqualTo(3)
        assertThat(report.suspends.cycles).isEqualTo(0)
    }

    @Test
    fun `SMBs are compared by who gives one`() {
        val smb = analyze(
            record(0), record(1, live(smb = 0.0), shadow(smb = 0.0)), record(2, live(smb = 0.2), shadow(smb = 0.5)),
            record(3, shadow = shadow(smb = 0.3)), record(4, live(smb = 1.0)), record(5, live(smb = 0.4))
        ).smb
        assertThat(smb).isEqualTo(SmbComparison(2, 1, 1, 2, smb.meanDeltaUnits, smb.totalDeltaUnits))
        assertThat(smb.totalDeltaUnits).isWithin(1e-9).of(0.3 + 0.3 - 1.0 - 0.4)
        assertThat(smb.meanDeltaUnits).isWithin(1e-9).of(-0.8 / 6)
    }

    @Test
    fun `suspends are counted against dosing above basal on the other side`() {
        val suspends = analyze(
            record(0, live(1.5), shadow(0.0)),
            record(1, live(0.5, smb = 0.1), shadow(0.0)),
            record(2, live(1.0), shadow(0.0)),              // at basal, not above
            record(3, live(0.0), shadow(0.0)),
            record(4, live(0.0), shadow(1.5)),
            record(5, live(0.0, smb = 0.3), shadow(1.5)),   // oref1 pairs an SMB with a zero basal, which is no suspend
            record(6, live(1.0), shadow(0.0), scheduled = 0.0)
        ).suspends
        assertThat(suspends).isEqualTo(SuspendComparison(cycles = 7, bothSuspended = 1, shadowSuspended = 4, liveSuspended = 2, shadowSuspendedLiveAbove = 2, liveSuspendedShadowAbove = 1))
    }

    @Test
    fun `set failures and violations are counted over all cycles, most frequent first`() {
        fun flagged(cycle: Int, state: String?, vararg violations: String, valid: Boolean = true) =
            record(cycle, shadow = shadow().copy(setFailureState = state, supervisorViolations = violations.toList(), valid = valid))

        val report = analyze(
            flagged(0, "OK"), flagged(1, "SUSPECTED", "LGS_VIOLATION"), flagged(2, "DETECTED", "SET_FAILURE_CAP", "LGS_VIOLATION", "LGS_VIOLATION"),
            flagged(3, "DETECTED", "SET_FAILURE_CAP", "LGS_VIOLATION", valid = false), flagged(4, null)
        )
        assertThat(report.setFailureStates).isEqualTo(mapOf("DETECTED" to 2L, "OK" to 1L, "SUSPECTED" to 1L))
        assertThat(report.supervisorViolations.toList()).containsExactly("LGS_VIOLATION" to 3L, "SET_FAILURE_CAP" to 2L).inOrder()
    }

    @Test
    fun `the largest divergences weigh basal over 30 min and SMB together`() {
        val report = analyze(
            record(0, live(1.0), shadow(2.0)),                        // +0.5
            record(1, live(4.0), shadow(0.0)),                        // -2.0
            record(2, live(1.0), shadow(0.0, smb = 0.5)),             // 0, they cancel out
            record(3, live(1.0, smb = 0.1), shadow(1.0, smb = 1.1)),  // +1.0
            record(4, live(2.0, 120), shadow(1.0)),                   // -0.5, as large as the first
            record(5, live(4.0, 15), shadow(1.0)),                    // -0.75, because the schedule of 1 U/h follows
            topN = 4
        )
        assertThat(report.largestDivergences.map { ((it.record.timestampMs - START) / (5 * MINUTE)).toInt() }).containsExactly(1, 3, 5, 0).inOrder()
        val expected = listOf(-2.0, 1.0, -0.75, 0.5)
        report.largestDivergences.zip(expected).forEach { (divergence, units) -> assertThat(divergence.netUnits).isWithin(1e-9).of(units) }
    }

    @Test
    fun `months of cycles leave a bounded report, and the order of the records matters`() {
        val analyzer = ShadowDivergenceAnalyzer(topN = 3)
        repeat(50_000) { analyzer.add(record(it, shadow = shadow(rate = (it % 500) / 100.0).copy(supervisorViolations = listOf("V$it")))) }
        val report = analyzer.report()
        assertThat(report.totalCycles).isEqualTo(50_000)
        assertThat(report.largestDivergences.map { it.shadowRateUph }).containsExactly(4.99, 4.99, 4.99)
        assertThat(report.supervisorViolations.size).isAtMost(101)
        assertThat(report.supervisorViolations.values.sum()).isEqualTo(50_000)
        assertThrows<IllegalArgumentException> { analyzer.add(record(49_999)) }
    }
}
