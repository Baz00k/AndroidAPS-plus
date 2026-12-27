package app.aaps.pump.ypsopump.emulator

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.shared.tests.AAPSLoggerTest
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.ZoneOffset
import kotlin.random.Random

class YpsoPumpKeyLogTest {

    private class RecordingLogger : AAPSLogger by AAPSLoggerTest() {

        val lines = mutableListOf<String>()

        override fun info(tag: LTag, message: String) {
            if (tag == LTag.PUMPEMULATOR) lines += message
        }
    }

    private val logger = RecordingLogger()

    private fun newPump(seed: Int = 3, aapsLogger: AAPSLogger? = logger) =
        YpsoPumpEmulator(aapsLogger = aapsLogger, clock = { PHONE_START }, zone = ZoneOffset.UTC, random = Random(seed))

    private fun keyLines() = logger.lines.filter { Regex("\\b[0-9a-f]{64}\\b").containsMatchIn(it) }

    private fun assertNames(line: String, pump: YpsoPumpEmulator) {
        assertThat(line).contains(pump.name)
        assertThat(line).contains(pump.address)
        assertThat(line).contains(pump.key.toHex())
    }

    @Test
    fun `a new, a restored and a replaced pump and a key exchange each log one line with the pump's name, address and key`() {
        val pump = newPump()
        assertNames(keyLines().single(), pump)

        val old = pump.key.toHex()
        pump.exchangeKey(Random(99))
        assertThat(keyLines()).hasSize(2)
        assertNames(keyLines().last(), pump)
        assertThat(keyLines().last()).doesNotContain(old)

        val oldName = pump.name
        pump.replaceWithNewPump(Random(42))
        assertThat(keyLines()).hasSize(3)
        assertNames(keyLines().last(), pump)
        assertThat(keyLines().last()).doesNotContain(oldName)

        val restored = YpsoPumpEmulator.restore(newPump(aapsLogger = null).saveState(), aapsLogger = logger, clock = { PHONE_START }, zone = ZoneOffset.UTC)
        assertThat(keyLines()).hasSize(4)
        assertNames(keyLines().last(), restored)
    }

}
