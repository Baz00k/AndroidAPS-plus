package app.aaps.e2e

import app.aaps.e2e.ScreenDriver.Companion.COMMAND_TIMEOUT
import app.aaps.e2e.scenario.PumpScenario
import app.aaps.e2e.scenario.PumpUnderTest
import app.aaps.e2e.ui.AbstractPumpUiTest
import app.aaps.e2e.ui.PumpScreens
import app.aaps.pump.ypsopump.emulator.YpsoEmulatorBleTransport

/** The YpsoPump screens, see [AbstractPumpUiTest]. */
class YpsoUiTest : AbstractPumpUiTest() {

    override fun pumpUnderTest(): PumpUnderTest = YpsoPumpUnderTest()
    override fun screens(): PumpScreens = YpsoScreens
}

/**
 * The YpsoPump pairing wizard (a scan, the pump picked, its key typed and checked on the pump), the history screen and
 * the unpair confirmation. The driver's screens cannot stop or start the insulin, and save no setting to the pump.
 */
object YpsoScreens : PumpScreens {

    override val unpairedMark = "Pair"
    override val pairedMark = "Unpair"

    override fun pair(screen: ScreenDriver, scenario: PumpScenario) {
        // The emulator advertises one pump, "YpsoPump_" and its serial number.
        screen.openVia(unpairedMark, expect = "YpsoPump_")
        screen.openVia("YpsoPump_", expect = "Open the pump key file")
        val key = (scenario.control as YpsoEmulatorBleTransport).pump.key
        screen.typeIntoTheField(key.joinToString("") { "%02x".format(it) })
        screen.clickButton("Check pump key")
        screen.waitForExactOrThrow("The YpsoPump is paired.", COMMAND_TIMEOUT)
        screen.openVia("OK", expect = pairedMark, exact = true)

        // A row the driver has not read yet, for [visitHistory].
        scenario.awaitQueueIdle(COMMAND_TIMEOUT)
        check(scenario.control.bolusOnPump(MENU_BOLUS)) { "The pump took no bolus on its menu" }
        scenario.awaitTrue("the bolus on the pump has ended", COMMAND_TIMEOUT) { !scenario.control.state().bolusRunning }
    }

    override fun visitHistory(screen: ScreenDriver): Boolean {
        screen.openVia("Pump history", expect = "Boluses")
        screen.click("Refresh")
        screen.waitForVisibleOrThrow(MENU_BOLUS_SHOWN, COMMAND_TIMEOUT)
        return true
    }

    override fun unpair(screen: ScreenDriver, scenario: PumpScenario) {
        screen.openVia(pairedMark, expect = "Unpair the YpsoPump?")
        screen.clickButton("OK")
        screen.waitForExactOrThrow(unpairedMark, COMMAND_TIMEOUT)
    }

    private const val MENU_BOLUS = 1.3
    private const val MENU_BOLUS_SHOWN = "Bolus: 1.30 U given"
}
