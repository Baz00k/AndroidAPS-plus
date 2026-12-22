package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.pump.ypsopump.history.FakeAaps
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_STATUS
import app.aaps.pump.ypsopump.protocol.YpsoChecksum
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A stop the pump makes by itself, for which it writes no history row, through the plugin on the emulator. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoOwnStopPluginTest {

    private val rig = TempBasalRig(RuntimeEnvironment.getApplication(), List(24) { 100 }, "ypso_own_stop_test.db")
    private val pump get() = rig.pump

    @After
    fun tearDown() = rig.close()

    private fun stops(): List<FakeAaps.Basal> = rig.aaps.validBasals.filter { it.type == PumpSync.TemporaryBasalType.PUMP_SUSPEND }

    private fun counted(): PumpSync.TemporaryBasalType? = rig.aaps.basalAt(rig.phone)?.type

    /** A status read five minutes on, with the history read it queues; the time of the read. */
    private fun statusLater(): Long {
        rig.minutes(5)
        return rig.phone.also { rig.status() }
    }

    /** What an alarm that stops the pump and is then confirmed would show: status in Stop, and no row for either. */
    private fun showStopped(stopped: Boolean) {
        rig.radio.rewrite = { c, _, body ->
            if (!stopped || c != SYSTEM_STATUS) null
            else YpsoChecksum.append(body.copyOf(body.size - YpsoChecksum.SIZE).also {
                it[MODE] = PumpMode.STOPPED.wire.toByte()
                it.fill(0, BASAL, BASAL + Int.SIZE_BYTES)
            })
        }
    }

    private fun startOnPumpWithNewCartridge() {
        assertThat(pump.changeCartridge(150.0)).isTrue()
        assertThat(pump.suspendOnPump(false)).isTrue()
    }

    @Test
    fun `a pump that ran empty counts as stopped from the status read that shows it to its Run row, once`() {
        rig.ready()
        rig.minutes(5)
        assertThat(rig.percent(50, 60).success).isTrue()
        rig.runQueue()
        rig.minutes(5)
        assertThat(pump.emptyCartridge()).isTrue()

        val shown = statusLater()
        statusLater()
        assertThat(counted()).isEqualTo(PumpSync.TemporaryBasalType.PUMP_SUSPEND)
        rig.minutes(2)
        val run = rig.phone
        startOnPumpWithNewCartridge()
        statusLater()
        statusLater()

        val stop = stops().single()
        assertThat(stop.timestamp).isEqualTo(shown)
        assertThat(stop.rate).isEqualTo(0.0)
        assertThat(stop.end).isIn(Range.closed(run - 1_000, run + 1_000))
        assertThat(rig.records().single().end).isLessThan(shown)
        assertThat(rig.aaps.basalAt(rig.phone)).isNull()
    }

    @Test
    fun `a pump that runs again without a Run row ends the stop at the last status read that showed it`() {
        rig.ready()
        showStopped(true)
        val shown = statusLater()
        val last = statusLater()
        showStopped(false)
        statusLater()

        assertThat(stops().map { it.timestamp to it.end }).containsExactly(shown to last)
    }

    @Test
    fun `a pump at 0 U counts as stopped although its status says Run`() {
        rig.ready()
        pump.suspendOnPump(true)
        assertThat(pump.changeCartridge(0.0)).isTrue()
        assertThat(pump.suspendOnPump(false)).isTrue()
        statusLater()
        statusLater()
        assertThat(counted()).isEqualTo(PumpSync.TemporaryBasalType.PUMP_SUSPEND)
    }

    @Test
    fun `Run or Stop pressed between a status read and its history read stands against that status`() {
        rig.ready()
        rig.minutes(5)
        assertThat(pump.emptyCartridge()).isTrue()
        rig.command { getPumpStatus("test") }
        startOnPumpWithNewCartridge()
        rig.runQueue()
        assertWithMessage("Run after the status read").that(stops()).isEmpty()

        rig.minutes(5)
        rig.command { getPumpStatus("test") }
        rig.seconds(10)
        val stopped = rig.phone
        assertThat(pump.suspendOnPump(true)).isTrue()
        rig.runQueue()
        assertWithMessage("Stop after the status read").that(counted()).isEqualTo(PumpSync.TemporaryBasalType.PUMP_SUSPEND)
        statusLater()
        assertThat(stops().single().timestamp).isIn(Range.closed(stopped - 1_000, stopped + 1_000))
    }

    @Test
    fun `a pump paired while it is stopped counts as stopped until it runs`() {
        assertThat(pump.suspendOnPump(true)).isTrue()
        rig.minutes(5)
        rig.pair()
        rig.runQueue()
        statusLater()
        assertThat(counted()).isEqualTo(PumpSync.TemporaryBasalType.PUMP_SUSPEND)

        assertThat(pump.suspendOnPump(false)).isTrue()
        statusLater()
        assertThat(stops()).hasSize(1)
        assertThat(rig.aaps.basalAt(rig.phone)).isNull()
    }

    private companion object {

        /** Offsets in the status body. */
        const val MODE = 0
        const val BASAL = 6
    }
}
