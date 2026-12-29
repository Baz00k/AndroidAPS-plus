package app.aaps.pump.ypsopump.basal

import app.aaps.pump.ypsopump.driver.KeyOffer
import app.aaps.pump.ypsopump.driver.checkOfferedKey
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.history.HistoryPhone
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EVENT_VALUE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SETTING_ID
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SETTING_VALUE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_DATE
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * The schedule read against the emulated pump in virtual time, each GATT frame taking the 60 ms one takes over the
 * air, with the driver's own session and link. Program A gives 0.50 U/h at 00:00 rising by 0.05 U/h each hour, B 0.40 U/h.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoScheduleReadTest {

    private val context = RuntimeEnvironment.getApplication()
    private val phones = mutableListOf<HistoryPhone>()

    @After
    fun tearDown() {
        phones.forEach { it.close() }
        context.deleteDatabase(FILE)
    }

    private suspend fun TestScope.phone(): HistoryPhone = HistoryPhone(this, context, FILE).also { phones += it }.also {
        it.rig.pump.switchProgramOnPump(BasalProgram.A)
        repeat(24) { hour -> it.rig.pump.setHourlyRateOnPump(BasalProgram.A, hour, A[hour] / 100.0) }
        repeat(24) { hour -> it.rig.pump.setHourlyRateOnPump(BasalProgram.B, hour, 0.4) }
        it.pair()
    }

    private val HistoryPhone.radioReads: Int get() = radio!!.readsOf(SETTING_VALUE)

    private suspend fun HistoryPhone.schedule(): ScheduleRead {
        if (!driver.isConnected) connect()
        return driver.readSchedule()
    }

    private fun profile(rates: List<Int>): List<Pair<Int, Double>> = rates.mapIndexed { hour, rate -> hour * 3600 to rate / 100.0 }

    @Test
    fun `a full read gives the active program, its rates and the pump clock`() = runTest {
        val phone = phone()

        val schedule = (phone.schedule() as ScheduleRead.Read).schedule

        assertThat(schedule.program).isEqualTo(BasalProgram.A)
        assertThat(schedule.rates).isEqualTo(A)
        assertThat(schedule.clock.pumpWallClock.toLocalDate()).isEqualTo(LocalDateTime.ofEpochSecond(phone.now() / 1000, 0, ZoneOffset.UTC).toLocalDate())
        assertThat(phone.driver.basal.schedule).isEqualTo(HeldSchedule(schedule, confirmed = true))
    }

    @Test
    fun `a program switch on the pump during a read is seen, and the schedule held before stays, no longer confirmed`() = runTest {
        val phone = phone()
        val first = (phone.schedule() as ScheduleRead.Read).schedule
        val base = phone.radioReads
        phone.radio!!.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 6) assertThat(phone.rig.pump.switchProgramOnPump(BasalProgram.B)).isTrue() }

        assertThat(phone.schedule()).isInstanceOf(ScheduleRead.ChangedDuringRead::class.java)
        assertThat(phone.driver.basal.schedule).isEqualTo(HeldSchedule(first, confirmed = false))
        assertThat(phone.driver.basal.wanted).isFalse()
        delay(YpsoBasal.waitBefore(0))
        assertThat(phone.driver.basal.wanted).isTrue()

        phone.radio!!.afterRead = { _, _ -> }
        val again = (phone.schedule() as ScheduleRead.Read).schedule
        assertThat(again.program).isEqualTo(BasalProgram.B)
        assertThat(again.rates).isEqualTo(List(24) { 40 })
        assertThat(phone.driver.basal.wanted).isFalse()
    }

    @Test
    fun `a rate changed on the pump between two reads is read`() = runTest {
        val phone = phone()
        assertThat((phone.schedule() as ScheduleRead.Read).schedule.rates[7]).isEqualTo(A[7])
        assertThat(phone.rig.pump.setHourlyRateOnPump(BasalProgram.A, 7, 2.0)).isTrue()

        val second = (phone.schedule() as ScheduleRead.Read).schedule

        assertThat(second.rates[7]).isEqualTo(200)
        assertThat(second.rates.filterIndexed { hour, _ -> hour != 7 }).isEqualTo(A.filterIndexed { hour, _ -> hour != 7 })
        assertThat(phone.driver.basal.check(profile(A))).isEqualTo(ProfileCheck.Differs(BasalProgram.A, mapOf(7 to A[7])))
    }

    @Test
    fun `a read that is interrupted is an answer lost and keeps the schedule held before, no longer confirmed, until a later read`() = runTest {
        val interruptions = mapOf<String, HistoryPhone.() -> Unit>(
            "link lost" to {
                val base = radioReads
                radio!!.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 10) rig.emulator.breakLink() }
            },
            "selector write not answered" to {
                val base = radio!!.writesOf(SETTING_ID)
                radio!!.stallWrite = { c, n -> c == SETTING_ID && n == base + 3 }
            },
            "read not answered" to {
                val base = radioReads
                radio!!.stall = { c, n -> c == SETTING_VALUE && n == base + 4 }
            },
            "past its deadline" to { radio!!.afterRead = { c, _ -> if (c == SETTING_VALUE) delay(4_000) } }
        )
        for ((name, interrupt) in interruptions) {
            val phone = phone()
            val first = (phone.schedule() as ScheduleRead.Read).schedule
            phone.interrupt()

            assertWithMessage(name).that(phone.schedule()).isInstanceOf(ScheduleRead.AnswerLost::class.java)

            assertWithMessage(name).that(phone.driver.basal.schedule).isEqualTo(HeldSchedule(first, confirmed = false))
            assertWithMessage(name).that(phone.driver.basal.check(profile(A))).isEqualTo(ProfileCheck.NotConfirmed)
            assertWithMessage(name).that(phone.driver.basal.wanted).isFalse()
            delay(YpsoBasal.waitBefore(0))
            assertWithMessage(name).that(phone.driver.basal.wanted).isTrue()
        }
    }

    @Test
    fun `a pump restart during a read ends it as a lost answer, and one after it leaves the schedule unconfirmed until read again`() = runTest {
        val phone = phone()
        phone.schedule()
        val base = phone.radio!!.readsOf(SETTING_VALUE)
        phone.radio!!.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 4) phone.rig.emulator.reboot() }
        assertThat(phone.schedule()).isInstanceOf(ScheduleRead.AnswerLost::class.java)

        phone.radio!!.afterRead = { _, _ -> }
        assertThat(phone.schedule()).isInstanceOf(ScheduleRead.Read::class.java)
        assertThat(phone.driver.basal.schedule?.confirmed).isTrue()
        assertThat(phone.driver.basal.wanted).isFalse()

        phone.rig.emulator.reboot()
        assertThat(phone.status()).isInstanceOf(StatusRead.Read::class.java)

        assertThat(phone.driver.basal.schedule?.confirmed).isFalse()
        assertThat(phone.driver.basal.wanted).isTrue()
        assertThat(phone.schedule()).isInstanceOf(ScheduleRead.Read::class.java)
        assertThat(phone.driver.basal.schedule?.confirmed).isTrue()
    }

    @Test
    fun `a new key installed during a read keeps nothing of it`() = runTest {
        val phone = phone()
        val first = (phone.schedule() as ScheduleRead.Read).schedule
        assertThat(phone.rig.pump.setHourlyRateOnPump(BasalProgram.A, 2, 1.5)).isTrue()
        val base = phone.radioReads
        phone.radio!!.afterRead = { c, n ->
            if (c == SETTING_VALUE && n == base + 3) {
                assertThat(phone.driver.offerKey(phone.rig.pump.exchangeKey())).isEqualTo(KeyOffer.Pending)
                launch { phone.driver.checkOfferedKey() }
                yield()
            }
        }

        assertThat(phone.schedule()).isEqualTo(ScheduleRead.Abandoned)

        assertThat(phone.driver.basal.schedule?.schedule).isEqualTo(first)
    }

    @Test
    fun `a history read running at the same time leaves both whole`() = runTest {
        val phone = phone()
        assertThat(phone.read()).isInstanceOf(HistoryOutcome.Read::class.java)
        phone.bolus(1.0)
        assertThat(phone.status()).isInstanceOf(StatusRead.Read::class.java)

        val history = async { phone.driver.readHistory(phone.serial, phone.sync) }
        val schedule = async { phone.driver.readSchedule() }

        assertThat(history.await()).isEqualTo(HistoryOutcome.Read(1, true))
        assertThat((schedule.await() as ScheduleRead.Read).schedule.rates).isEqualTo(A)
    }

    @Test
    fun `a program change row and a clock change row read again above a held cursor trigger nothing more`() = runTest {
        val phone = phone()
        assertThat(phone.read()).isInstanceOf(HistoryOutcome.Read::class.java)
        assertThat(phone.rig.pump.squareBolusOnPump(2.0, 120)).isTrue()
        assertThat(phone.rig.pump.setClockOnPump(LocalDateTime.ofEpochSecond(phone.now() / 1000 + 30, 0, ZoneOffset.UTC))).isTrue()
        assertThat(phone.rig.pump.switchProgramOnPump(BasalProgram.B)).isTrue()
        phone.read()
        assertThat(phone.driver.basal.wanted).isTrue()
        phone.schedule()
        assertThat(phone.driver.basal.wanted).isFalse()

        val rowsReadBefore = phone.radio!!.reads[EVENT_VALUE] ?: 0
        phone.read()

        assertThat((phone.radio!!.reads[EVENT_VALUE] ?: 0) - rowsReadBefore).isAtLeast(4)
        assertThat(phone.driver.basal.wanted).isFalse()
        assertThat(phone.driver.basal.schedule?.confirmed).isTrue()
    }

    @Test
    fun `a clock read across the pump's midnight reads the time again, and a date that keeps moving is not read`() = runTest {
        val phone = phone()
        val dates = phone.radio!!.readsOf(SYSTEM_DATE)
        phone.radio!!.afterRead = { c, n -> if (c == SYSTEM_DATE && n == dates + 1) phone.rig.pump.setClockOnPump(LocalDateTime.of(2027, 1, 1, 0, 0, 1)) }
        val read = phone.schedule() as ScheduleRead.Read
        assertThat(read.schedule.clock.pumpWallClock.toLocalDate()).isEqualTo(java.time.LocalDate.of(2027, 1, 1))
        assertThat(read.schedule.clock.pumpWallClock.hour).isEqualTo(0)

        val again = phone.radio!!.readsOf(SYSTEM_DATE)
        phone.radio!!.afterRead = { c, n ->
            if (c == SYSTEM_DATE && n == again + 1) phone.rig.pump.setClockOnPump(LocalDateTime.of(2027, 2, 1, 0, 0, 1))
            if (c == SYSTEM_DATE && n == again + 2) phone.rig.pump.setClockOnPump(LocalDateTime.of(2027, 3, 1, 0, 0, 1))
        }
        assertThat(phone.schedule()).isEqualTo(ScheduleRead.NotRead("the pump's date changed twice during the clock read"))
    }

    @Test
    fun `a key the pump rejects during a read ends it, unconfirmed, with the key problem raised, and no read is tried without a key`() = runTest {
        val phone = phone()
        phone.schedule()
        val base = phone.radioReads
        phone.radio!!.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 3) phone.rig.pump.expireKey() }

        assertThat(phone.schedule()).isEqualTo(ScheduleRead.NotRead("the pump rejected the key"))
        assertThat(phone.driver.problem.value).isEqualTo(app.aaps.pump.ypsopump.driver.YpsoProblem.KEY_REJECTED)
        assertThat(phone.driver.basal.schedule?.confirmed).isFalse()

        val reads = phone.radioReads
        assertThat(phone.driver.readSchedule()).isEqualTo(ScheduleRead.NotRead("no usable key"))
        assertThat(phone.radioReads).isEqualTo(reads)
    }

    @Test
    fun `a key rejected before a read leaves the schedule unconfirmed without a read`() = runTest {
        val phone = phone()
        phone.schedule()
        phone.rig.pump.expireKey()
        assertThat(phone.status()).isEqualTo(StatusRead.KeyRejected)
        assertThat(phone.driver.basal.schedule?.confirmed).isTrue()

        assertThat(phone.driver.readSchedule()).isEqualTo(ScheduleRead.NotRead("no usable key"))

        assertThat(phone.driver.basal.schedule?.confirmed).isFalse()
    }

    private companion object {

        const val FILE = "ypso_schedule_read_test.db"
        val A = List(24) { 50 + 2 * it }
    }
}
