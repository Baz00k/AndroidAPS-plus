package app.aaps.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.rx.events.EventProfileChangeRequested
import app.aaps.di.testGraphs
import app.aaps.e2e.scenario.AbstractPumpScenarioTest
import app.aaps.e2e.scenario.PumpScenario
import app.aaps.e2e.scenario.PumpUnderTest
import app.aaps.pump.ypsopump.R
import app.aaps.pump.ypsopump.di.YpsoAccessors
import app.aaps.pump.ypsopump.emulator.YpsoEmulatorBleTransport
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The YpsoPump driver against its emulator, through the real command queue. See [AbstractPumpScenarioTest]. The tests
 * here are for what only the YpsoPump does.
 */
@RunWith(AndroidJUnit4::class)
class YpsoScenarioTest : AbstractPumpScenarioTest() {

    override fun pumpUnderTest(): PumpUnderTest = YpsoPumpUnderTest()

    /**
     * The pump runs empty in the bolus and stops, for which it writes no Stop row: AAPS counts no basal until the user has
     * changed the cartridge and started it. Its empty cartridge raises an alarm that would stay into the next test.
     */
    @Test
    override fun aBolusThePumpStopsCountsWhatItGave() {
        super.aBolusThePumpStopsCountsWhatItGave()
        scenario.awaitQueueIdle()
        assertWithMessage("the empty pump stopped").that(scenario.control.state().suspended).isTrue()
        scenario.checkSuspend()
        assertWithMessage("a new cartridge").that(emulator.pump.changeCartridge(NEW_CARTRIDGE)).isTrue()
        assertWithMessage("a start on the pump").that(scenario.control.suspendOnPump(false)).isTrue()
        scenario.readStatusOnNewLink()
        scenario.checkSuspend()
        testGraphs.uiInteraction.stopAlarm("scenario end")
    }

    @Ignore("What a YpsoPump's status reads at an occlusion was never seen, and the rows of its alarm history cannot be read yet")
    @Test
    override fun anOcclusionRaisesAnAlarm() {
    }

    /**
     * The pump takes no basal profile: AAPS sets a profile switch only once the user has programmed its rates on the
     * pump. Until then the switch is refused with the driver's reason, and AAPS keeps the profile it ran.
     */
    @Test
    fun aProfileSwitchIsSetOnceThePumpIsProgrammedWithIt() {
        scenario.bringUp()
        scenario.pair()

        assertWithMessage("the switch is set while the pump holds the old rates").that(scenario.profileWrittenOnce(SWITCHED_PERCENT)).isFalse()
        assertWithMessage("AAPS runs the profile at").that(runningPercentage()).isEqualTo(PAIRED_PERCENT)
        val program = checkNotNull(plugin.driver.basal.schedule?.schedule?.program) { "The driver holds no schedule" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val toSet = context.getString(R.string.ypsopump_basal_rate_to_set, "00:00-24:00", "0.60")
        val reason = context.getString(R.string.ypsopump_basal_differs, program.name, toSet)
        assertWithMessage("the reason AAPS shows").that(shown(NotificationId.FAILED_UPDATE_PROFILE)).isEqualTo(reason)

        val rate = PumpScenario.BASAL_RATE * SWITCHED_PERCENT / PERCENT
        assertWithMessage("the user programs the pump").that(scenario.control.programBasalOnPump(List(HOURS_PER_DAY) { rate })).isTrue()
        testGraphs.rxBus.send(EventProfileChangeRequested())
        scenario.awaitTrue("AAPS runs the switch at $SWITCHED_PERCENT %", PROFILE_TIMEOUT) { runningPercentage() == SWITCHED_PERCENT }
        scenario.awaitQueueIdle()
        assertWithMessage("the reason is still shown").that(shown(NotificationId.FAILED_UPDATE_PROFILE)).isNull()
        scenario.checkStatusShown()
    }

    /**
     * The pump stops taking the key while it gives a bolus, and goes on alone. The user is told, the queue gives up
     * instead of waiting for a pump it cannot talk to, and once the new key is in, AAPS has that bolus and the one given
     * on the pump in between, each once.
     */
    @Test
    fun bolusesWhileThePumpRejectsTheKeyAreCountedOnceTheNewKeyIsIn() {
        scenario.bringUp()
        scenario.pair()
        val answer = scenario.startUserBolus(BOLUS_WITH_KEY_LOST)
        scenario.awaitGiven(KEY_LOST_AT)
        emulator.pump.expireKey()

        assertWithMessage("the bolus is reported as given").that(scenario.await(answer)).isFalse()
        scenario.checkAlarm()
        scenario.checkAlarm(NotificationId.PUMP_ERROR)
        assertWithMessage("status read with the rejected key").that(scenario.readStatus().success).isFalse()
        awaitBolusEnd()
        scenario.checkBolusRecords()
        assertWithMessage("a bolus on the pump").that(scenario.control.bolusOnPump(BOLUS)).isTrue()
        awaitBolusEnd()

        emulator.pump.exchangeKey()
        YpsoPumpUnderTest().importKey(scenario)
        assertWithMessage("the pump gave").that(scenario.control.state().boluses).containsExactly(BOLUS_WITH_KEY_LOST, BOLUS).inOrder()
        scenario.checkBolusRecords()
    }

    /**
     * The pump restarts under a temp basal: it comes back in Stop, not knowing its insulin level, and stays there until
     * the user has changed the cartridge and started it. AAPS must not count the temp basal on, neither while the pump is
     * stopped nor once it runs again, and must give a bolus again without any help.
     */
    @Test
    fun aPumpRestartStopsTheInsulinUntilTheUserStartsThePump() {
        scenario.bringUp()
        scenario.pair()
        assertWithMessage("temp basal").that(scenario.tempBasal(TEMP_BASAL_RATE, TEMP_BASAL_MINUTES).success).isTrue()
        scenario.checkTempBasal()
        emulator.reboot()
        assertWithMessage("the pump is in Stop").that(scenario.control.state().suspended).isTrue()

        scenario.readStatusOnNewLink()
        scenario.checkSuspend()
        assertWithMessage("the insulin level AAPS shows").that(plugin.reservoirLevel.value).isNull()
        assertWithMessage("bolus while the pump is in Stop").that(scenario.bolus(BOLUS).success).isFalse()
        scenario.checkBolusRecords()

        assertWithMessage("a new cartridge").that(emulator.pump.changeCartridge(NEW_CARTRIDGE)).isTrue()
        assertWithMessage("a start on the pump").that(scenario.control.suspendOnPump(false)).isTrue()
        scenario.readStatusOnNewLink()
        scenario.checkSuspend()
        scenario.checkTempBasal()
        assertWithMessage("bolus after the restart").that(scenario.bolus(BOLUS).success).isTrue()
        scenario.checkBolusRecords()
        scenario.checkStatusShown()
    }

    /**
     * A read of the basal schedule fails after a good one, so AAPS no longer knows that the pump still runs its rates. The
     * loop goes on with the rate last read: its reduction is sent and counted, and an increase is refused.
     */
    @Test
    fun aReductionIsSentWhileTheBasalScheduleIsInDoubt() {
        scenario.bringUp()
        scenario.pair()
        assertWithMessage("a fault on the schedule read").that(emulator.loseSettingRead()).isTrue()
        plugin.readScheduleNow()
        scenario.awaitTrue("the schedule read failed", PROFILE_TIMEOUT) { plugin.driver.basal.schedule?.confirmed == false }
        scenario.awaitQueueIdle()

        assertWithMessage("the base rate AAPS loops with").that(plugin.baseBasalRate.cU).isEqualTo(PumpScenario.BASAL_RATE)
        val reduction = scenario.loopTempBasal(PumpScenario.BASAL_RATE / 2, TEMP_BASAL_MINUTES)
        assertWithMessage("reduction: ${reduction.comment}").that(reduction.success).isTrue()
        assertWithMessage("percent on the pump").that(scenario.control.state().tempBasal?.percent).isEqualTo(50)
        scenario.checkTempBasal()

        val increase = scenario.loopTempBasal(TEMP_BASAL_RATE, TEMP_BASAL_MINUTES)
        val reason = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.ypsopump_tbr_schedule_not_confirmed)
        assertWithMessage("increase").that(increase.success).isFalse()
        assertWithMessage("the reason").that(increase.comment).isEqualTo(reason)
        assertWithMessage("percent on the pump").that(scenario.control.state().tempBasal?.percent).isEqualTo(50)
        scenario.checkTempBasal()
        assertWithMessage("the schedule is still in doubt").that(plugin.driver.basal.schedule?.confirmed).isFalse()
    }

    private fun awaitBolusEnd() =
        scenario.awaitTrue("the pump ended the bolus", PumpScenario.BOLUS_TIMEOUT) { !scenario.control.state().bolusRunning }

    private val emulator get() = scenario.control as YpsoEmulatorBleTransport

    private val plugin get() = (testGraphs.rootGraph as YpsoAccessors).ypsoPumpPlugin

    private fun runningPercentage(): Int? =
        runBlocking { testGraphs.persistenceLayer.getEffectiveProfileSwitchActiveAt(testGraphs.dateUtil.now()) }?.originalPercentage

    private fun shown(id: NotificationId): String? = testGraphs.notificationManager.notifications.value.firstOrNull { it.id == id }?.text

    private companion object {

        const val BOLUS = 0.5
        const val BOLUS_WITH_KEY_LOST = 2.0
        const val KEY_LOST_AT = 0.2

        /** 200 % of the basal. */
        const val TEMP_BASAL_RATE = 1.0
        const val TEMP_BASAL_MINUTES = 30
        const val NEW_CARTRIDGE = 150.0

        const val PAIRED_PERCENT = 100

        /** 0.6 U/h, a rate the pump's menu holds. */
        const val SWITCHED_PERCENT = 120
        const val PERCENT = 100.0
        const val HOURS_PER_DAY = 24

        /** A status read and a schedule read, with room. */
        const val PROFILE_TIMEOUT = 120_000L
    }
}
