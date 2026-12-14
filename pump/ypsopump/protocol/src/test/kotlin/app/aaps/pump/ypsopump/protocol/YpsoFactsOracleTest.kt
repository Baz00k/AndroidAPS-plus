package app.aaps.pump.ypsopump.protocol

import app.aaps.core.interfaces.pump.ble.BleAdapter
import app.aaps.core.interfaces.pump.ble.BleGatt
import app.aaps.core.interfaces.pump.ble.BleScanner
import app.aaps.core.interfaces.pump.ble.BleTransportListener
import app.aaps.core.interfaces.pump.ble.PairingState
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.GattLink
import app.aaps.pump.ypsopump.protocol.ble.GattRead
import app.aaps.pump.ypsopump.protocol.ble.GattWrite
import app.aaps.pump.ypsopump.protocol.ble.MessageRead
import app.aaps.pump.ypsopump.protocol.ble.MessageWrite
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.protocol.ble.readMessage
import app.aaps.pump.ypsopump.protocol.ble.writeMessage
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.File

/** The facts document is the oracle: these tests fail when it and the code disagree. */
class YpsoFactsOracleTest {

    private val document: List<String> by lazy {
        val path = System.getProperty("ypso.factsDocument")
        assertWithMessage("system property ypso.factsDocument, set by the module's build file").that(path).isNotNull()
        val file = File(path!!)
        assertWithMessage("facts document at $path").that(file.isFile).isTrue()
        file.readLines()
    }

    private fun table(section: String): List<Map<String, String>> {
        val start = document.indexOfFirst { it.startsWith("## ") && it.removePrefix("## ").trim() == section }
        assertWithMessage("section $section").that(start).isAtLeast(0)
        val rows = document.drop(start + 1).dropWhile { !it.startsWith("|") }.takeWhile { it.startsWith("|") }
        val header = cells(rows.first())
        return rows.drop(2).map { row -> header.zip(cells(row)).toMap() }
    }

    private fun cells(row: String) = row.trim().removePrefix("|").removeSuffix("|").split(" | ").map { it.trim() }

    private val statusRows by lazy { table("Final-frame status codes") }

    private fun codesSeenOn(context: String): Set<Int> =
        statusRows.filter { it.getValue("Seen on") == context }.mapNotNull { code(it) }.toSet()

    private fun code(row: Map<String, String>): Int? = row.getValue("Code").substringBefore(' ').toIntOrNull()

    private val tableCodes by lazy { statusRows.mapNotNull(::code).toSet() }
    private val seenOnWrite by lazy { codesSeenOn("final write frame") - 0 }
    private val seenOnRead by lazy { codesSeenOn("read") }
    private val outsideTable = listOf(1, 8, 132, 137, 142, 255, 256, -1, -133, Int.MIN_VALUE)

    @Test
    fun `the status table has a context for every row`() {
        assertThat(setOf("final write frame", "write, frame not recorded", "read", "connect", "not seen"))
            .containsAtLeastElementsIn(statusRows.map { it.getValue("Seen on") }.toSet())
        assertThat(seenOnWrite).isNotEmpty()
        assertThat(seenOnRead).isNotEmpty()
    }

    @Test
    fun `a write maps exactly the codes the document saw on a final write frame`() = runTest {
        for (code in seenOnWrite) {
            assertThat(write(atFrame = 4, GattWrite.Status(code))).isEqualTo(MessageWrite.FinalFrameStatus(YpsoWriteStatus.of(code)!!))
            assertThat(write(atFrame = 2, GattWrite.Status(code))).isEqualTo(MessageWrite.UnknownOutcome(2, code))
        }
        for (code in (tableCodes - seenOnWrite - 0) + outsideTable) {
            assertWithMessage("final frame status $code").that(write(atFrame = 4, GattWrite.Status(code))).isEqualTo(MessageWrite.UnknownOutcome(4, code))
            assertWithMessage("frame 2 status $code").that(write(atFrame = 2, GattWrite.Status(code))).isEqualTo(MessageWrite.UnknownOutcome(2, code))
        }
        assertThat(write(atFrame = 4, GattWrite.NoCallback)).isEqualTo(MessageWrite.UnknownOutcome(4, null))
        assertThat(write(atFrame = 2, GattWrite.NoCallback)).isEqualTo(MessageWrite.UnknownOutcome(2, null))
        assertThat(write(atFrame = 4, GattWrite.Success)).isEqualTo(MessageWrite.Accepted)
        assertThat(YpsoWriteStatus.entries.map { it.code }.toSet()).isEqualTo(seenOnWrite)
    }

    @Test
    fun `a read maps exactly the codes the document saw on a read`() = runTest {
        for (code in seenOnRead) {
            assertThat(read(atFrame = 1, GattRead.Status(code))).isEqualTo(MessageRead.ReadStatus(1, YpsoReadStatus.of(code)!!))
            assertThat(read(atFrame = 3, GattRead.Status(code))).isEqualTo(MessageRead.ReadStatus(3, YpsoReadStatus.of(code)!!))
        }
        for (code in (tableCodes - seenOnRead - 0) + outsideTable) {
            assertWithMessage("frame 1 status $code").that(read(atFrame = 1, GattRead.Status(code))).isEqualTo(MessageRead.UnknownOutcome(1, code))
            assertWithMessage("frame 3 status $code").that(read(atFrame = 3, GattRead.Status(code))).isEqualTo(MessageRead.UnknownOutcome(3, code))
        }
        assertThat(read(atFrame = 1, GattRead.NoCallback)).isEqualTo(MessageRead.UnknownOutcome(1, null))
        assertThat(read(atFrame = 3, GattRead.NoCallback)).isEqualTo(MessageRead.UnknownOutcome(3, null))
        assertThat(YpsoReadStatus.entries.map { it.code }.toSet()).isEqualTo(seenOnRead)
    }

    @Test
    fun `the characteristics are the ones the document grades seen`() {
        val prefix = "669a0c20-0008-969e-e211-"
        val uuid = Regex("""`([0-9a-f]{12}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})`""")
        val documented = table("GATT services and characteristics")
            .filter { it.getValue("Grade").startsWith("Seen") }
            .flatMap { row -> uuid.findAll(row.getValue("Characteristic")).map { it.groupValues[1] }.toList() }
            .map { if (it.length == 12) prefix + it else it }
            .toSet()
        val coded = YpsoCharacteristic.entries.map { it.uuid }.toSet() +
            setOf(YpsoCharacteristic.CONTROL_SERVICE, YpsoCharacteristic.EXTENDED_READ_SERVICE, YpsoCharacteristic.CLIENT_CHARACTERISTIC_CONFIG)
        assertThat(coded).isEqualTo(documented)
    }

    private val frames = listOf(
        "142fd1c1c017eb4678c3d76ff187e084cb6782c8", "24458af9006a106c3385e60aed47898cab13c3df",
        "34a3656123c7a7a3de8d5c250269614216d7bc9e", "44d72b3f175dd6024a2c2d528e1ddf48"
    ).map { GattRead.Value(hex(it)) }

    private suspend fun write(atFrame: Int, result: GattWrite): MessageWrite =
        Scripted(writes = List(atFrame - 1) { GattWrite.Success } + result + List(4 - atFrame) { GattWrite.Success })
            .writeMessage(YpsoCharacteristic.BOLUS_START_STOP, ByteArray(67))

    private suspend fun read(atFrame: Int, result: GattRead): MessageRead =
        Scripted(reads = frames.take(atFrame - 1) + result + frames.drop(atFrame)).readMessage(YpsoCharacteristic.SYSTEM_STATUS)

    private class Scripted(reads: List<GattRead> = emptyList(), writes: List<GattWrite> = emptyList()) : YpsoBleTransport {

        private val reads = ArrayDeque(reads)
        private val writes = ArrayDeque(writes)
        override suspend fun read(characteristic: YpsoCharacteristic): GattRead = reads.removeFirst()
        override suspend fun write(characteristic: YpsoCharacteristic, value: ByteArray): GattWrite = writes.removeFirst()
        override suspend fun enableNotifications(characteristic: YpsoCharacteristic): GattWrite = GattWrite.Success
        override fun notifications(characteristic: YpsoCharacteristic): Flow<ByteArray> = emptyFlow()
        override suspend fun connect(address: String): GattConnect = error("unused")
        override val link: StateFlow<GattLink> = MutableStateFlow(GattLink.Ready(1))
        override val adapter: BleAdapter get() = error("unused")
        override val scanner: BleScanner get() = error("unused")
        override val gatt: BleGatt get() = error("unused")
        override val pairingState: StateFlow<PairingState> = MutableStateFlow(PairingState())
        override fun updatePairingState(state: PairingState) = Unit
        override fun setListener(listener: BleTransportListener?) = Unit
    }
}
