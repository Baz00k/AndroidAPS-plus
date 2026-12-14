package app.aaps.pump.ypsopump.bench

import app.aaps.pump.ypsopump.protocol.YpsoAccessPassword
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.ACCESS_PASSWORD
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.ALARM_COUNT
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.ALARM_INDEX
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.BASE_SERVICE_VERSION
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.CONTROL_SERVICE_VERSION
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EVENT_COUNT
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EVENT_INDEX
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EVENT_VALUE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EXTENDED_READ
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.HISTORY_SERVICE_VERSION
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SETTINGS_SERVICE_VERSION
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SETTING_ID
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SETTING_VALUE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SUPERVISOR_SOFTWARE_VERSION
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_DATE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_HISTORY_COUNT
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_HISTORY_INDEX
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_STATUS
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_TIME
import app.aaps.pump.ypsopump.protocol.YpsoEncoding
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.GattStep
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class BenchProbeTest {

    private val keyHex = "c0ffee00".repeat(8)
    private val key = ByteArray(32) { keyHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private val address = "EC:2A:F0:12:34:56"
    private val base = mapOf("key" to keyHex, "address" to address)
    private val bench = base + ("bench" to BENCH_STATEMENT)

    private class Phone(private val scope: TestScope, private val start: LocalDateTime) : BenchPhone {

        var bluetooth = true
        override val androidVersion = "16"
        override fun elapsedMillis(): Long = scope.testScheduler.currentTime
        override fun now(): LocalDateTime = start.plusNanos(elapsedMillis() * 1_000_000)
        override fun bluetoothOn(): Boolean = bluetooth
    }

    private class Run(val pump: ScriptedPump, val report: BenchReport, val log: List<String>) {

        val text: String get() = report.render()
        val sent: List<ScriptedPump.Write> get() = pump.writes
    }

    private fun TestScope.probe(
        args: Map<String, String>,
        clock: LocalDateTime = LocalDateTime.of(2026, 12, 14, 12, 0),
        setUp: ScriptedPump.(Phone) -> Unit = {}
    ): Run {
        val pump = ScriptedPump(key, address, backgroundScope)
        val phone = Phone(this, clock)
        pump.setUp(phone)
        val log = mutableListOf<String>()
        lateinit var report: BenchReport
        val job = launch { report = BenchProbe(pump, phone) { log += it }.run(args) }
        testScheduler.advanceUntilIdle()
        check(job.isCompleted) { "the probe did not finish" }
        return Run(pump, report, log)
    }

    private fun r(characteristic: YpsoCharacteristic, frames: Int = 4) = listOf("R $characteristic") + List(frames - 1) { "R $EXTENDED_READ" }
    private fun w(characteristic: YpsoCharacteristic, frames: Int = 4) = List(frames) { "W $characteristic" }
    private val open = listOf("connect", "W $ACCESS_PASSWORD", "N ${YpsoCharacteristic.BOLUS_NOTIFICATION}", "R ${YpsoCharacteristic.MASTER_SOFTWARE_VERSION}")
    private val close = listOf("close")
    private val status = r(SYSTEM_STATUS)
    private fun select(already: Boolean = false) = r(SETTING_ID) + if (already) emptyList() else w(SETTING_ID) + r(SETTING_ID)
    private val witness = r(EVENT_COUNT) + r(EVENT_INDEX) + r(EVENT_INDEX) + w(EVENT_INDEX) + r(EVENT_INDEX)
    private fun newest(rows: Int = 3) = w(EVENT_INDEX) + r(EVENT_INDEX) + List(rows) { r(EVENT_VALUE) }.flatten()

    // Interlocks

    @Test
    fun `no step named sends nothing and lists the steps`() = runTest {
        val run = probe(base)
        assertThat(run.pump.ops).isEmpty()
        assertThat(run.text).contains("nothing was sent")
        BenchSteps.all.forEach { assertThat(run.text).contains("  ${it.name}: ") }
    }

    @Test
    fun `an unknown step sends nothing`() = runTest {
        val run = probe(bench + ("step" to "bolus"))
        assertThat(run.pump.ops).isEmpty()
        assertThat(run.text).contains("no step is called \"bolus\"")
    }

    @Test
    fun `a writing step without the bench statement sends nothing`() = runTest {
        for (step in BenchSteps.all.filter { it.writes }) {
            val run = probe(base + rateArgs + ("step" to step.name) + ("bench" to "yes"))
            assertThat(run.pump.ops).isEmpty()
            assertThat(run.text).contains("REFUSED: step ${step.name} writes to the pump")
        }
    }

    @Test
    fun `every step that writes says so in its definition`() {
        assertThat(BenchSteps.all.filter { it.writes }.map { it.name }).containsExactly(
            "basal-rate", "program-switch", "clock-date", "clock-time", "counter-floor", "counter-jump", "counter-reuse",
            "reboot-before", "reboot-after", "setting-selector-advance", "tag-flip"
        )
    }

    @Test
    fun `a read-only step cannot write past the guard`() = runTest {
        val pump = ScriptedPump(key, address, backgroundScope)
        val guarded = GuardedTransport(pump, BenchReport(), Phone(this, LocalDateTime.of(2026, 12, 14, 12, 0)), writesAllowed = false)
        pump.connect(address)
        pump.ops.clear()
        for (characteristic in YpsoCharacteristic.entries - ACCESS_PASSWORD) {
            val refused = runCatching { guarded.write(characteristic, byteArrayOf(0x11, 0)) }.exceptionOrNull()
            assertThat(refused).isInstanceOf(ProbeRefusal::class.java)
        }
        assertThat(pump.ops).isEmpty()
    }

    @Test
    fun `no characteristic outside the six the probe needs can be written or notified even with the bench statement`() = runTest {
        val pump = ScriptedPump(key, address, backgroundScope)
        val guarded = GuardedTransport(pump, BenchReport(), Phone(this, LocalDateTime.of(2026, 12, 14, 12, 0)), writesAllowed = true)
        pump.connect(address)
        pump.ops.clear()
        val writable = setOf(ACCESS_PASSWORD, SETTING_ID, SETTING_VALUE, SYSTEM_DATE, SYSTEM_TIME, EVENT_INDEX)
        for (characteristic in YpsoCharacteristic.entries - writable) {
            assertThat(runCatching { guarded.write(characteristic, byteArrayOf(0x11, 0)) }.exceptionOrNull()).isInstanceOf(ProbeRefusal::class.java)
        }
        for (characteristic in YpsoCharacteristic.entries - YpsoCharacteristic.BOLUS_NOTIFICATION) {
            assertThat(runCatching { guarded.enableNotifications(characteristic) }.exceptionOrNull()).isInstanceOf(ProbeRefusal::class.java)
        }
        assertThat(pump.ops).isEmpty()
    }

    @Test
    fun `a step that needs a start counter sends nothing without one`() = runTest {
        val run = probe(bench + rateArgs + ("step" to "basal-rate"))
        assertThat(run.pump.ops).isEmpty()
        assertThat(run.text).contains("needs -e startCounter")
    }

    @Test
    fun `a missing or invalid step argument sends nothing`() = runTest {
        val run = probe(bench + ("step" to "basal-rate") + ("startCounter" to "4001") + ("program" to "B") + ("hour" to "24") + ("rate" to "55"))
        assertThat(run.pump.ops).isEmpty()
        assertThat(run.text).contains("-e hour 24 is outside 0..23")
    }

    @Test
    fun `a malformed key or address sends nothing`() = runTest {
        assertThat(probe(mapOf("step" to "session", "key" to "abc", "address" to address)).pump.ops).isEmpty()
        assertThat(probe(mapOf("step" to "session", "key" to keyHex, "address" to "EC2AF0123456")).pump.ops).isEmpty()
    }

    @Test
    fun `the rate step refuses the active program`() = runTest {
        val run = probe(rateRun + ("program" to "A"))
        assertThat(run.pump.ops).isEqualTo(open + status + select() + r(SETTING_VALUE) + close)
        assertThat(run.sent.map { it.characteristic }).containsExactly(SETTING_ID)
        assertThat(run.text).contains("REFUSED: program A is active")
    }

    @Test
    fun `the rate and program steps refuse a pump with a cartridge`() = runTest {
        for (step in listOf("basal-rate", "program-switch")) {
            val run = probe(rateRun + ("step" to step)) { reservoir = 12_000 }
            assertThat(run.pump.ops).isEqualTo(open + status + close)
            assertThat(run.text).contains("a cartridge is in")
        }
    }

    @Test
    fun `a failed restore is the report's first line`() = runTest {
        val run = probe(rateRun) { reject = { if (it.characteristic == SETTING_VALUE && it.plaintext.contentEquals(glb(83))) 8 else null } }
        assertThat(run.text.lines().first()).isEqualTo("RESTORE FAILED: program B hour 05 (setting 43) now holds 55 cU/h; it held 83 cU/h before")
        assertThat(run.pump.settings[43]).isEqualTo(55)
    }

    @Test
    fun `the key, the address, the password and the serial appear nowhere in the report or the log`() = runTest {
        val password = (YpsoAccessPassword.forAddress(address) as YpsoEncoding.Ok).value.hex()
        val forbidden = listOf(keyHex, password, address.replace(":", ""), address.replace(":", "-"), "10123456", "123456") + address.split(":").windowed(3).map { it.joinToString(":") }
        for (step in BenchSteps.all.map { it.name } + listOf("")) {
            val run = probe(bench + rateArgs + clockArgs + ("startCounter" to "4001") + ("rebootBefore" to "20") + ("lastCounterBefore" to "4000") + ("lastReadCounter" to "9") + ("step" to step))
            val everything = (run.text + "\n" + run.log.joinToString("\n")).lowercase()
            assertThat(everything).doesNotContain(address.lowercase())
            forbidden.forEach { assertThat(everything).doesNotContain(it.lowercase()) }
        }
    }

    @Test
    fun `every run ends with the counters, and a writing run with its last write counter`() = runTest {
        val run = probe(rateRun)
        assertThat(run.text.lines().last()).isEqualTo("LAST WRITE COUNTER USED: 4005; next run: -e startCounter 4006")
        assertThat(run.text).contains("counters seen: reboot 21, read counter first 1001")
        assertThat(probe(base + ("step" to "session")).text.lines().last()).isEqualTo("no write counter used this run")
    }

    // Steps

    @Test
    fun `session reads versions and one encrypted status`() = runTest {
        val run = probe(base + ("step" to "session"))
        assertThat(run.pump.ops).isEqualTo(
            open + listOf(SUPERVISOR_SOFTWARE_VERSION, CONTROL_SERVICE_VERSION, BASE_SERVICE_VERSION, SETTINGS_SERVICE_VERSION, HISTORY_SERVICE_VERSION).map { "R $it" } + status + close
        )
        assertThat(run.text).contains("firmware (master): V05.00.52")
        assertThat(run.text).contains("OBSERVATION: an encrypted status read opened under the key and decoded")
        assertThat(run.sent).isEmpty()
    }

    @Test
    fun `session reports a key the pump does not use`() = runTest {
        val run = probe(base + ("step" to "session") + ("key" to "00".repeat(32)))
        assertThat(run.text).contains("do not open: envelope does not authenticate under this key")
    }

    @Test
    fun `a link that does not open ends the run after the connect`() = runTest {
        val run = probe(base + ("step" to "session")) { connectResult = GattConnect.NotBonded }
        assertThat(run.pump.ops).isEqualTo(listOf("connect") + close)
        assertThat(run.text).contains("connect: NotBonded")
    }

    @Test
    fun `close-without-disconnect closes and times the pump's next advertisement`() = runTest {
        val run = probe(base + ("step" to "close-without-disconnect")) { advertiseAfterMillis = 3_500 }
        assertThat(run.pump.ops).isEqualTo(open + status + listOf("close", "scan start", "scan stop") + close)
        assertThat(run.text).contains("OBSERVATION: the pump advertised 3500 ms after the close")
    }

    @Test
    fun `idle-link waits for the drop and times the advertisement`() = runTest {
        val run = probe(base + ("step" to "idle-link")) {
            advertiseAfterMillis = 4_000
            launchDrop(this, 125_000)
        }
        assertThat(run.pump.ops).isEqualTo(open + status + listOf("scan start", "scan stop") + close)
        assertThat(run.text).contains("OBSERVATION: the link ended after 125000 ms idle: Dropped(status=8)")
        assertThat(run.text).contains("OBSERVATION: the pump advertised 4000 ms after the link ended")
    }

    @Test
    fun `idle-link reports a link still ready at its limit`() = runTest {
        val run = probe(base + ("step" to "idle-link") + ("idleSeconds" to "60"))
        assertThat(run.pump.ops).isEqualTo(open + status + close)
        assertThat(run.text).contains("OBSERVATION: the link was still ready after 60 s idle")
    }

    @Test
    fun `drop-watch records Bluetooth off, the bond state while off and the drop`() = runTest {
        val run = probe(base + ("step" to "drop-watch")) { phone ->
            val pump = this
            backgroundScope.launch {
                delay(7_000)
                phone.bluetooth = false
                pump.bluetoothOn = false
                delay(1_200)
                pump.drop(19)
            }
        }
        assertThat(run.pump.ops).isEqualTo(open + status + listOf("bond state") + close)
        assertThat(run.text).contains("OBSERVATION: Bluetooth off at +7000 ms; link then Ready(number=1); bond state while off: NONE")
        assertThat(run.text).contains("OBSERVATION: the link left ready at +8500 ms: Dropped(status=19)")
    }

    @Test
    fun `drop-watch reports no disconnect after Bluetooth off`() = runTest {
        val run = probe(base + ("step" to "drop-watch")) { phone ->
            backgroundScope.launch {
                delay(3_000)
                phone.bluetooth = false
            }
        }
        assertThat(run.text).contains("OBSERVATION: no disconnect reached the transport within 10 s of Bluetooth off; the link still reads Ready(number=1)")
    }

    @Test
    fun `basal-rate writes the inactive program, reads back, restores and reads again`() = runTest {
        val run = probe(rateRun)
        assertThat(run.pump.ops).isEqualTo(
            open + status +
                select() + r(SETTING_VALUE) +
                select() + r(SETTING_VALUE) +
                select(already = true) + w(SETTING_VALUE) +
                select(already = true) + r(SETTING_VALUE) +
                select(already = true) + w(SETTING_VALUE) +
                select(already = true) + r(SETTING_VALUE) +
                select() + r(SETTING_VALUE) +
                close
        )
        assertThat(run.sent.map { it.characteristic to it.counter }).containsExactly(
            SETTING_ID to 4001L, SETTING_ID to 4002L, SETTING_VALUE to 4003L, SETTING_VALUE to 4004L, SETTING_ID to 4005L
        ).inOrder()
        assertThat(run.sent[2].plaintext).isEqualTo(glb(55))
        assertThat(run.sent[3].plaintext).isEqualTo(glb(83))
        assertThat(run.pump.settings[43]).isEqualTo(83)
        assertThat(run.text).contains("ORIGINAL: program B hour 05 (setting 43) holds 83 cU/h")
        assertThat(run.text).contains("OBSERVATION: read-back of program B hour 05 (setting 43): 55 cU/h (wrote 55, held 83)")
        assertThat(run.text).contains("OBSERVATION: program B hour 05 (setting 43) holds 83 cU/h again")
        assertThat(run.report.restoreFailed).isFalse()
    }

    @Test
    fun `basal-rate reselects when the selector moved after a value read`() = runTest {
        val run = probe(rateRun) { settingAdvancesOnValueRead = true }
        assertThat(run.sent.filter { it.characteristic == SETTING_VALUE }.map { it.applied }).containsExactly(true, true)
        assertThat(run.pump.settings[43]).isEqualTo(83)
        assertThat(run.pump.settings[44]).isEqualTo(84)
        assertThat(run.report.restoreFailed).isFalse()
    }

    @Test
    fun `basal-rate does not restore a rate the pump refused`() = runTest {
        val run = probe(rateRun) { reject = { if (it.characteristic == SETTING_VALUE) 8 else null } }
        assertThat(run.sent.filter { it.characteristic == SETTING_VALUE }).hasSize(1)
        assertThat(run.text).contains("OBSERVATION: rate write of 55 cU/h to program B hour 05 (setting 43): frame 4 status 8: unknown outcome (fact X19)")
        assertThat(run.text).contains("the pump still holds the original; nothing to restore")
        assertThat(run.report.restoreFailed).isFalse()
    }

    @Test
    fun `program-switch switches, waits for the operator, switches back and reads the newest events`() = runTest {
        val run = probe(bench + ("step" to "program-switch") + ("startCounter" to "4001") + ("screenSeconds" to "20"))
        assertThat(run.pump.ops).isEqualTo(
            open + status +
                select() + r(SETTING_VALUE) +
                select(already = true) + w(SETTING_VALUE) +
                select(already = true) + r(SETTING_VALUE) +
                select(already = true) + w(SETTING_VALUE) +
                select(already = true) + r(SETTING_VALUE) +
                newest() + close
        )
        assertThat(run.sent.filter { it.characteristic == SETTING_VALUE }.map { it.plaintext.toList() }).containsExactly(glb(10).toList(), glb(3).toList()).inOrder()
        assertThat(run.pump.settings[1]).isEqualTo(3)
        assertThat(run.text).contains("LOOK AT THE PUMP'S SCREEN NOW: does it show program B?")
        assertThat(run.text).contains("waiting 20 s")
    }

    @Test
    fun `clock-date writes tomorrow, reads back, writes the phone's date and reads again`() = runTest {
        val run = probe(bench + ("step" to "clock-date") + ("startCounter" to "4001") + ("clockChecksum" to "yes"))
        assertThat(run.pump.ops).isEqualTo(
            open + status + r(SYSTEM_DATE, 3) + r(SYSTEM_TIME, 3) + w(SYSTEM_DATE) + r(SYSTEM_DATE, 3) + w(SYSTEM_DATE) + r(SYSTEM_DATE, 3) + newest() + close
        )
        assertThat(run.sent.take(2).map { it.plaintext.toList() }).containsExactly(
            ProbeEncoders.date(LocalDate.of(2026, 12, 15), true).toList(), ProbeEncoders.date(LocalDate.of(2026, 12, 14), true).toList()
        ).inOrder()
        assertThat(run.text).contains("OBSERVATION: date reads 2026-12-15 after writing 2026-12-15 (it read 2026-12-14)")
        assertThat(run.pump.date).isEqualTo(LocalDate.of(2026, 12, 14))
        assertThat(run.report.restoreFailed).isFalse()
    }

    @Test
    fun `clock-date without a checksum is three frames and an unchanged date needs no restore`() = runTest {
        val run = probe(bench + ("step" to "clock-date") + ("startCounter" to "4001") + ("clockChecksum" to "no"))
        assertThat(run.pump.ops).isEqualTo(open + status + r(SYSTEM_DATE, 3) + r(SYSTEM_TIME, 3) + w(SYSTEM_DATE, 3) + r(SYSTEM_DATE, 3) + newest() + close)
        assertThat(run.text).contains("the pump still holds its date; nothing to restore")
    }

    @Test
    fun `clock-date reconnects when the link drops after the write, and says so first when it cannot`() = runTest {
        val reconnected = probe(bench + ("step" to "clock-date") + ("startCounter" to "4001") + ("clockChecksum" to "yes")) { dropAfterWriteTo = SYSTEM_DATE }
        assertThat(reconnected.pump.date).isEqualTo(LocalDate.of(2026, 12, 14))
        assertThat(reconnected.text).contains("reopen attempt 1 of 6")
        assertThat(reconnected.report.restoreFailed).isFalse()

        val lost = probe(bench + ("step" to "clock-date") + ("startCounter" to "4001") + ("clockChecksum" to "yes")) {
            dropAfterWriteTo = SYSTEM_DATE
            connectResultAfterFirst(this)
        }
        assertThat(lost.text.lines().first()).isEqualTo("RESTORE FAILED: pump date unknown after a write of 2026-12-15; it held 2026-12-14 before. Set the date on the pump.")
    }

    @Test
    fun `the clock steps write nothing when the pump's clock does not read`() = runTest {
        val date = probe(bench + ("step" to "clock-date") + ("startCounter" to "4001") + ("clockChecksum" to "yes")) { unreadable += SYSTEM_DATE }
        assertThat(date.sent).isEmpty()
        assertThat(date.text).contains("REFUSED: the pump's date did not read, so no date was written")
        val time = probe(bench + ("step" to "clock-time") + ("startCounter" to "4001") + ("clockChecksum" to "yes") + ("offsetMinutes" to "30")) { unreadable += SYSTEM_TIME }
        assertThat(time.sent).isEmpty()
        assertThat(time.text).contains("REFUSED: the pump's time did not read, so no time was written")
    }

    @Test
    fun `clock-date refuses near midnight`() = runTest {
        val run = probe(bench + ("step" to "clock-date") + ("startCounter" to "4001") + ("clockChecksum" to "yes"), clock = LocalDateTime.of(2026, 12, 14, 23, 50))
        assertThat(run.sent).isEmpty()
        assertThat(run.text).contains("within 15 minutes of midnight")
    }

    @Test
    fun `clock-time writes the offset time, reads back, writes the phone's time and reads again`() = runTest {
        val run = probe(bench + ("step" to "clock-time") + ("startCounter" to "4001") + ("clockChecksum" to "yes") + ("offsetMinutes" to "-30"))
        assertThat(run.pump.ops).isEqualTo(
            open + status + r(SYSTEM_TIME, 3) + r(SYSTEM_DATE, 3) + w(SYSTEM_TIME, 3) + r(SYSTEM_TIME, 3) + w(SYSTEM_TIME, 3) + r(SYSTEM_TIME, 3) + newest() + close
        )
        assertThat(run.sent.first().plaintext).isEqualTo(ProbeEncoders.time(LocalTime.of(11, 30), true))
        assertThat(run.text).contains("OBSERVATION: time reads 11:30 after writing 11:30 (it read 12:00)")
        assertThat(run.pump.time).isEqualTo(LocalTime.of(12, 0))
        assertThat(run.report.restoreFailed).isFalse()
    }

    @Test
    fun `clock-time reports a restore the pump refused first`() = runTest {
        val run = probe(bench + ("step" to "clock-time") + ("startCounter" to "4001") + ("clockChecksum" to "yes") + ("offsetMinutes" to "45")) {
            reject = { if (it.characteristic == SYSTEM_TIME && it.counter == 4002L) 130 else null }
        }
        assertThat(run.text.lines().first()).isEqualTo("RESTORE FAILED: pump time now 12:45 while the phone reads 12:00; it held 12:00 before. Set the time on the pump.")
    }

    @Test
    fun `counter-floor raises the counter until a witnessed selector write is applied`() = runTest {
        val run = probe(bench + ("step" to "counter-floor") + ("floorJump" to "3000") + ("attempts" to "2")) { writeFloor = 4000 }
        assertThat(run.pump.ops).isEqualTo(open + status + witness + witness + close)
        assertThat(run.sent.map { it.counter to it.status }).containsExactly(1L to 139, 3001L to 139).inOrder()
        assertThat(run.text).contains("OBSERVATION: floor attempt 1: final frame status 139 (COUNTER_BELOW_FLOOR); not applied: the selector stayed at 5")
        assertThat(run.text).contains("OBSERVATION: no attempt was accepted; the floor is above 3001")
        assertThat(run.text).contains("this step is designed to provoke final-frame status 139")
        assertThat(run.text.lines().last()).isEqualTo("LAST WRITE COUNTER USED: 3001; next run: -e startCounter 3002")
    }

    @Test
    fun `counter-floor stops at the first accepted counter`() = runTest {
        val run = probe(bench + ("step" to "counter-floor") + ("startCounter" to "10") + ("floorJump" to "4096")) { writeFloor = 4000 }
        assertThat(run.sent.map { it.counter to it.status }).containsExactly(10L to 139, 4106L to 0).inOrder()
        assertThat(run.text).contains("OBSERVATION: write counter 4106 was accepted; the floor is 4106")
    }

    @Test
    fun `counter-floor tells auto-advance from acceptance`() = runTest {
        val run = probe(bench + ("step" to "counter-floor") + ("attempts" to "1")) { reject = { eventIndex++; 139 } }
        assertThat(run.text).contains("not applied: the selector moved one step (5 -> 6), as a value read's auto-advance would (fact H6)")
    }

    @Test
    fun `a witnessed write is not sent when an index read moves the index`() = runTest {
        val moving = probe(bench + ("step" to "counter-jump") + ("startCounter" to "4001")) { movingIndex(this) }
        assertThat(moving.sent).isEmpty()
        assertThat(moving.text).contains("the event index moved between two index reads")
    }

    @Test
    fun `counter-jump writes a baseline and a jump, each witnessed`() = runTest {
        val run = probe(bench + ("step" to "counter-jump") + ("startCounter" to "4001")) { maxJump = 500 }
        assertThat(run.pump.ops).isEqualTo(open + status + witness + witness + close)
        assertThat(run.sent.map { it.counter to it.status }).containsExactly(4001L to 0, 5001L to 139).inOrder()
        assertThat(run.text).contains("OBSERVATION: a jump of 1000 from accepted 4001: not applied: the selector stayed at")
    }

    @Test
    fun `counter-reuse reuses the accepted counter towards a far target`() = runTest {
        val run = probe(bench + ("step" to "counter-reuse") + ("startCounter" to "4001")) { reuseApplies = true }
        assertThat(run.pump.ops).isEqualTo(open + status + witness + witness + close)
        assertThat(run.sent.map { it.counter to it.status }).containsExactly(4001L to 0, 4001L to 139).inOrder()
        assertThat(run.text).contains("the next write reuses counter 4001 and is designed to return status 139")
        assertThat(run.text).contains("OBSERVATION: reused counter 4001: final frame status 139 (COUNTER_BELOW_FLOOR); applied: the selector moved")
        assertThat(run.text.lines().last()).isEqualTo("LAST WRITE COUNTER USED: 4001; next run: -e startCounter 4002")
    }

    @Test
    fun `reboot-before prints the reboot counter and the accepted write counter`() = runTest {
        val run = probe(bench + ("step" to "reboot-before") + ("startCounter" to "4001"))
        assertThat(run.pump.ops).isEqualTo(open + status + witness + close)
        assertThat(run.text).contains("NEXT: reboot the pump by storage mode (fact R1), then run reboot-after with -e rebootBefore 21 -e lastCounterBefore 4001")
    }

    @Test
    fun `reboot-after refuses a pump that has not rebooted`() = runTest {
        val run = probe(bench + ("step" to "reboot-after") + ("rebootBefore" to "21") + ("lastCounterBefore" to "4001"))
        assertThat(run.pump.ops).isEqualTo(open + status + close)
        assertThat(run.sent).isEmpty()
        assertThat(run.text).contains("REFUSED: the reboot counter still reads 21")
    }

    @Test
    fun `reboot-after tries counter 1, then the counter after the old floor`() = runTest {
        val run = probe(bench + ("step" to "reboot-after") + ("rebootBefore" to "21") + ("lastCounterBefore" to "4001")) {
            reboot = 22
            writeFloor = 4001
        }
        assertThat(run.pump.ops).isEqualTo(open + status + witness + witness + close)
        assertThat(run.sent.map { it.counter to it.status }).containsExactly(1L to 139, 4002L to 0).inOrder()
        assertThat(run.text).contains("reboot counter 21 -> 22")
    }

    @Test
    fun `key-change compares the first read counter with the old key's last`() = runTest {
        val run = probe(base + ("step" to "key-change") + ("lastReadCounter" to "1500"))
        assertThat(run.pump.ops).isEqualTo(open + status + close)
        assertThat(run.text).contains("OBSERVATION: read counter 1001 under this key, reboot 21; the old key's last was 1500: lower")
    }

    @Test
    fun `setting-selector-advance reads the selector around one value read`() = runTest {
        val stays = probe(bench + ("step" to "setting-selector-advance") + ("startCounter" to "4001"))
        assertThat(stays.pump.ops).isEqualTo(open + status + select(already = true) + r(SETTING_ID) + r(SETTING_VALUE) + r(SETTING_ID) + close)
        assertThat(stays.text).contains("it stayed")
        val moves = probe(bench + ("step" to "setting-selector-advance") + ("startCounter" to "4001")) {
            settingSelector = 1
            settingAdvancesOnValueRead = true
        }
        assertThat(moves.pump.ops).isEqualTo(open + status + select() + r(SETTING_ID) + r(SETTING_VALUE) + r(SETTING_ID) + close)
        assertThat(moves.text).contains("it advanced by one")
    }

    @Test
    fun `history-counts reads the three rings' counts and indexes`() = runTest {
        val run = probe(base + ("step" to "history-counts"))
        assertThat(run.pump.ops).isEqualTo(
            open + status + listOf(EVENT_COUNT, EVENT_INDEX, ALARM_COUNT, ALARM_INDEX, SYSTEM_HISTORY_COUNT, SYSTEM_HISTORY_INDEX).flatMap { r(it) } + close
        )
        assertThat(run.text).contains("alarm count = 200")
        assertThat(run.text).contains("system count = 600")
    }

    @Test
    fun `extended-read-interleave reads a selector frame between status frames 1 and 2`() = runTest {
        val run = probe(base + ("step" to "extended-read-interleave"))
        assertThat(run.pump.ops).isEqualTo(open + status + listOf("R $SYSTEM_STATUS", "R $SETTING_ID") + List(3) { "R $EXTENDED_READ" } + status + close)
        assertThat(run.text).contains("OBSERVATION: status read: frames 0x14 0x24 0x34 0x44 reassemble but do not open")
        assertThat(run.text).contains("OBSERVATION: selector read: frames 0x14 0x24 0x34 0x44 reassemble and open")
    }

    @Test
    fun `tag-flip sends one damaged selector write and checks the session after`() = runTest {
        val run = probe(bench + ("step" to "tag-flip") + ("startCounter" to "4001"))
        assertThat(run.pump.ops).isEqualTo(open + status + witness + status + close)
        assertThat(run.sent.single().status).isEqualTo(138)
        assertThat(run.text).contains("tag byte 0 flipped")
        assertThat(run.text).contains("OBSERVATION: damaged tag: frame 4 status 138: unknown outcome (fact X19); not applied: the selector stayed at 5")
    }

    private val rateArgs = mapOf("program" to "B", "hour" to "5", "rate" to "55")
    private val clockArgs = mapOf("clockChecksum" to "yes", "offsetMinutes" to "30")
    private val rateRun = bench + rateArgs + ("step" to "basal-rate") + ("startCounter" to "4001")

    private fun glb(value: Long): ByteArray = ProbeEncoders.settingValue(value)

    private fun TestScope.launchDrop(pump: ScriptedPump, afterMillis: Long) {
        backgroundScope.launch {
            delay(afterMillis)
            pump.drop(8)
        }
    }

    private fun connectResultAfterFirst(pump: ScriptedPump) {
        pump.onConnect = { count -> if (count > 1) GattConnect.NoCallback(GattStep.CONNECTION) else null }
    }

    private fun movingIndex(pump: ScriptedPump) {
        pump.onEventIndexRead = { pump.eventIndex++ }
    }
}
