package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

// The temporary basal situations of `AbstractPumpScenarioTest`, without a device. The profile is one block of 0.5 U/h,
// as the scenarios' is, so their rates are the same percents here. After each step the queued commands run, and AAPS
// and the pump must agree as `PumpScenario.checkTempBasal` asks.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoTempBasalScenarioTest {

    private val rig = TempBasalRig(RuntimeEnvironment.getApplication(), List(24) { BASE }, FILE)

    @After
    fun tearDown() = rig.close()

    private fun step(run: () -> PumpEnactResult): PumpEnactResult = run().also {
        rig.runQueue()
        rig.minutes(5)
    }

    @Test
    fun `the loop's temp basals reach the pump, twelve steps in a row`() {
        rig.ready()
        val steps = listOf<Pair<String, () -> PumpEnactResult>>(
            "a high temp" to { rig.absolute(HIGH, LOOP_MINUTES, enforceNew = false) },
            "the same high temp again" to { rig.absolute(HIGH, LOOP_MINUTES, enforceNew = false) },
            "a zero temp while the high temp runs" to { rig.absolute(0.0, LOOP_MINUTES, enforceNew = false) },
            "the same zero temp again" to { rig.absolute(0.0, LOOP_MINUTES, enforceNew = false) },
            "the dialog at the base rate while the zero temp runs" to { rig.absolute(BASE / 100.0, LOOP_MINUTES) },
            "the dialog at the base rate with no temp" to { rig.absolute(BASE / 100.0, LOOP_MINUTES) },
            "a zero temp" to { rig.absolute(0.0, LOOP_MINUTES, enforceNew = false) },
            "a high temp while the zero temp runs" to { rig.absolute(HIGH, LOOP_MINUTES, enforceNew = false) },
            "the dialog at the base rate while the high temp runs" to { rig.absolute(BASE / 100.0, LOOP_MINUTES) },
            "a high temp" to { rig.absolute(HIGH, LOOP_MINUTES, enforceNew = false) },
            "back to the base rate" to { rig.cancel(enforceNew = false) },
            "back to the base rate with no temp" to { rig.cancel(enforceNew = false) }
        )
        val enacted = mutableListOf<Boolean>()
        for ((name, run) in steps) {
            val result = run()
            rig.runQueue()
            assertWithMessage(name).that(result.success).isTrue()
            rig.checkTempBasal(name)
            enacted += result.enacted
        }
        assertThat(rig.status()).contains("YpsoReadHistory")
        rig.checkTempBasal("status read")
        assertThat(enacted).containsExactly(true, false, true, false, true, false, true, true, true, true, true, true).inOrder()
        assertThat(rig.records().map { it.rate }).containsExactly(200.0, 0.0, 0.0, 200.0, 200.0).inOrder()
        assertThat(rig.records().zipWithNext().all { (a, b) -> a.end <= b.timestamp }).isTrue()
    }

    private class LostCancel(val name: String, val stillRuns: Boolean, val lose: () -> Boolean)

    @Test
    fun `a temp basal cancel whose answer, check or command is lost is unknown, and known after status reads`() {
        val cases = listOf(
            LostCancel("answer lost", stillRuns = false) { rig.emulator.loseAnswer(EmulatedCommand.TEMP_BASAL_STOP) },
            LostCancel("answer and check lost", stillRuns = false) { rig.emulator.loseAnswer(EmulatedCommand.TEMP_BASAL_STOP) && rig.emulator.loseAnswer(EmulatedCommand.STATUS) },
            LostCancel("command lost", stillRuns = true) { rig.emulator.loseCommand(EmulatedCommand.TEMP_BASAL_STOP) }
        )
        rig.ready()
        for (case in cases) {
            startedAsTheScenarioDoes()
            assertWithMessage(case.name).that(case.lose()).isTrue()

            val result = rig.cancel()

            assertWithMessage(case.name).that(result.success).isFalse()
            assertWithMessage(case.name).that(result.comment).startsWith("${R.string.ypsopump_tbr_stop_unknown}")
            assertWithMessage("${case.name}: the pump runs it").that(rig.pump.state(linkUp = false).tempBasal != null).isEqualTo(case.stillRuns)
            assertWithMessage("${case.name}: AAPS counts it until the pump is read").that(rig.records().last().end).isGreaterThan(rig.phone)
            rig.seconds(LOST_ANSWER_SECONDS)
            rig.runQueue()
            rig.seconds(LOST_ANSWER_SECONDS)
            rig.status()
            rig.status()
            rig.checkTempBasal(case.name)
        }
    }

    /**
     * The scenario's temp basal and the history read it queues, as the shared scenario runs them through the queue: the
     * next step follows within seconds, not minutes, so a record given a whole minute would still run at its check.
     */
    private fun startedAsTheScenarioDoes() {
        assertThat(rig.absolute(TEMP, TEMP_MINUTES).success).isTrue()
        rig.runQueue()
        rig.seconds(HISTORY_READ_SECONDS)
        rig.checkTempBasal()
    }

    @Test
    fun `a lost temp basal is known as the pump runs it`() {
        rig.ready()
        assertThat(rig.emulator.loseCommand(EmulatedCommand.TEMP_BASAL_START)).isTrue()

        val result = rig.absolute(LOW, TEMP_MINUTES)

        assertWithMessage("the fault fired: the pump runs none").that(rig.pump.state(linkUp = false).tempBasal).isNull()
        assertThat(result.success).isEqualTo(rig.pump.state(linkUp = false).tempBasal != null)
        rig.runQueue()
        rig.status()
        rig.checkTempBasal()
        assertThat(rig.aaps.allBasals.filter { it.temporaryId != null }.map { it.valid }).containsExactly(false)
    }

    private companion object {

        const val FILE = "ypso_temp_basal_scenario_test.db"
        const val BASE = 50
        const val HIGH = 1.0
        const val TEMP = 1.0
        const val LOW = 0.25
        const val LOOP_MINUTES = 30
        const val TEMP_MINUTES = 30

        /** As on an Android emulator through the queue: a history read after a command, and a lost answer's wait. */
        const val HISTORY_READ_SECONDS = 4
        const val LOST_ANSWER_SECONDS = 8
    }
}
