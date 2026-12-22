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
 * The YpsoPump pairing wizard (a scan, the pump picked, its key typed and checked on the pump) and the unpair
 * confirmation. The driver has no history screen, and its screens cannot stop or start the insulin.
 */
object YpsoScreens : PumpScreens {

    override val unpairedMark = "Pair"
    override val pairedMark = "Unpair"

    override fun pair(screen: ScreenDriver, scenario: PumpScenario) {
        // The emulator advertises one pump, "YpsoPump_" and its serial number.
        screen.openVia(unpairedMark, expect = "YpsoPump_")
        screen.openVia("YpsoPump_", expect = "Enter the pump key")
        val key = (scenario.control as YpsoEmulatorBleTransport).pump.key
        screen.typeIntoTheField(key.joinToString("") { "%02x".format(it) })
        screen.clickButton("Check pump key")
        screen.waitForExactOrThrow("The YpsoPump is paired.", COMMAND_TIMEOUT)
        screen.openVia("OK", expect = pairedMark, exact = true)
    }

    override fun unpair(screen: ScreenDriver, scenario: PumpScenario) {
        screen.openVia(pairedMark, expect = "Unpair the YpsoPump from AAPS?")
        screen.clickButton("OK")
        screen.waitForExactOrThrow(unpairedMark, COMMAND_TIMEOUT)
    }
}
