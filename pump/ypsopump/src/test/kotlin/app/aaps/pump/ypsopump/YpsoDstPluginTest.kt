package app.aaps.pump.ypsopump

import app.aaps.core.data.pump.defs.TimeChangeType
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.BOLUS_STATUS
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.EVENT_COUNT
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_DATE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_TIME
import com.google.common.truth.Expect
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mockingDetails
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * The plugin on the emulator across a change of the phone's local time, with the phone's and the pump's time virtual.
 * The pump's clock is set right before the change and has no zone. Program A gives another rate in every hour, so the
 * rate tells the hour the driver takes for the pump's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoDstPluginTest {

    @get:Rule val expect: Expect = Expect.create()

    private var made: TempBasalRig? = null
    private val rig get() = made!!
    private lateinit var zone: ZoneId

    /** Ready 10 min before [change] in [zone], the pump's clock the phone's. */
    private fun readyBefore(change: Instant, zone: ZoneId) {
        this.zone = zone
        made = TempBasalRig(RuntimeEnvironment.getApplication(), RATES, FILE, start = change.toEpochMilli() - 10 * MINUTE_MILLIS, zone = zone)
        rig.ready()
    }

    @After
    fun tearDown() {
        made?.close()
    }

    private fun posts(id: NotificationId): List<Any?> = mockingDetails(rig.notificationManager).invocations
        .filter { it.method.name == "post" && it.arguments[0] == id }.map { it.arguments[1] }

    private fun clockPosts() = posts(NotificationId.PUMP_WARNING)

    private fun clockDismissals(): Int = mockingDetails(rig.notificationManager).invocations
        .count { it.method.name == "dismiss" && it.arguments[0] == NotificationId.PUMP_WARNING }

    private fun phoneWall(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(rig.phone), zone)

    private fun at(change: Instant, minutes: Long) {
        rig.phone = change.toEpochMilli() + minutes * MINUTE_MILLIS
    }

    private fun expectPumpReadsPhone(what: String) {
        val apart = Duration.between(phoneWall(), rig.pump.clockOnPump()).abs()
        expect.withMessage("$what: the pump's clock ${rig.pump.clockOnPump()} against the phone's ${phoneWall()}").that(apart).isAtMost(Duration.ofSeconds(2))
    }

    private fun timeWrites() = rig.radio.writesOf(SYSTEM_TIME)
    private fun dateWrites() = rig.radio.writesOf(SYSTEM_DATE)

    /**
     * A 50 % temporary basal runs across [change] and a menu bolus is given before it. After the change an increase is
     * refused, then a status read leads to the set; a menu bolus after it. The pump read [oldHour] before the set.
     */
    private fun followsTheChange(change: Instant, oldHour: Int, newHour: Int) {
        readyBefore(change, BERLIN)
        val started = rig.percent(50, 60)
        expect.withMessage(started.comment).that(started.success).isTrue()
        rig.runQueue()
        val record = rig.records().last()
        val firstBolusAt = rig.phone
        expect.that(rig.pump.bolusOnPump(0.5)).isTrue()
        at(change, 5)

        val increase = rig.percent(150, 30)
        expect.withMessage(increase.comment).that(increase.success).isFalse()
        expect.that(increase.comment).startsWith("${R.string.ypsopump_tbr_clock_off}")
        val ran = rig.status()

        expect.withMessage("what ran").that(ran).contains("YpsoFollowDst")
        expectPumpReadsPhone("after the set")
        expect.withMessage("base rate").that(rig.plugin.baseBasalRate.cU).isEqualTo(RATES[newHour] / 100.0)
        expect.withMessage("clock notification").that(clockPosts()).isEmpty()
        val told = posts(NotificationId.INSIGHT_DATE_TIME_UPDATED)
        expect.that(told).hasSize(1)
        told.forEach { expect.that(it as String).matches("${R.string.ypsopump_clock_followed} %02d:(\\d\\d) %02d:\\1".format(oldHour, newHour)) }
        expect.withMessage("time writes").that(timeWrites()).isEqualTo(1)
        expect.withMessage("date writes").that(dateWrites()).isEqualTo(0)
        val after = rig.records().last()
        expect.withMessage("the temporary basal record").that(listOf(after.timestamp, after.duration, after.rate)).isEqualTo(listOf(record.timestamp, record.duration, record.rate))
        expect.that(rig.plugin.canHandleDST()).isTrue()

        rig.minutes(1)
        val secondBolusAt = rig.phone
        expect.that(rig.pump.bolusOnPump(0.7)).isTrue()
        rig.minutes(1)
        rig.status()
        for ((at, units) in listOf(firstBolusAt to 0.5, secondBolusAt to 0.7)) {
            val held = rig.aaps.validBoluses.filter { it.amount == units }
            expect.withMessage("$units U").that(held).hasSize(1)
            held.forEach { expect.withMessage("$units U at its time").that(it.timestamp - at).isIn(-BOLUS_SLACK_MILLIS..BOLUS_SLACK_MILLIS) }
        }
        expect.withMessage("time writes at the end").that(timeWrites()).isEqualTo(1)
    }

    @Test
    fun `after the spring change a status read sets the pump's time, once, and tells the user, with no clock notification`() =
        followsTheChange(BERLIN_SPRING, oldHour = 2, newHour = 3)

    @Test
    fun `after the autumn change a status read sets the pump's time back, once, and tells the user, with no clock notification`() =
        followsTheChange(BERLIN_AUTUMN, oldHour = 3, newHour = 2)

    @Test
    fun `the pump out of reach for 2 h across the change is set at the first read after`() {
        readyBefore(BERLIN_SPRING, BERLIN)
        at(BERLIN_SPRING, 120)

        rig.status()

        expect.withMessage("time writes").that(timeWrites()).isEqualTo(1)
        expectPumpReadsPhone("after the set")
        expect.withMessage("clock notification").that(clockPosts()).isEmpty()
    }

    @Test
    fun `the pump out of reach for 25 h across the change is not set and the clock notification is posted`() {
        readyBefore(BERLIN_SPRING, BERLIN)
        at(BERLIN_SPRING, 25 * 60)

        rig.status()

        expect.withMessage("time writes").that(timeWrites()).isEqualTo(0)
        expect.that(clockPosts()).containsExactly("${R.string.ypsopump_clock_behind} 60")
    }

    private fun expectCapped(what: String) {
        expect.withMessage("$what: time writes").that(timeWrites()).isEqualTo(3)
        expect.withMessage("$what: clock notification").that(clockPosts()).containsExactly("${R.string.ypsopump_clock_behind} 60")
        repeat(2) {
            rig.minutes(5)
            rig.status()
        }
        expect.withMessage("$what: time writes after further reads").that(timeWrites()).isEqualTo(3)
        expect.withMessage("$what: date writes").that(dateWrites()).isEqualTo(0)
    }

    @Test
    fun `writes the pump never takes stop at three, each after a read, and then the clock notification is posted`() {
        readyBefore(BERLIN_SPRING, BERLIN)
        repeat(5) { rig.emulator.loseClockWrite() }
        at(BERLIN_SPRING, 5)

        val ran = rig.status()

        expect.withMessage("what ran").that(ran.count { it == "YpsoFollowDst" }).isEqualTo(3)
        ran.forEachIndexed { index, name -> if (name == "YpsoFollowDst") expect.withMessage("$ran at $index").that(ran[index - 1]).isEqualTo("YpsoReadHistory") }
        expectCapped("lost")
    }

    @Test
    fun `writes the pump accepts while keeping its clock stop at three, and then the clock notification is posted`() {
        readyBefore(BERLIN_SPRING, BERLIN)
        rig.radio.afterWrite = { characteristic, _ -> if (characteristic == SYSTEM_TIME) rig.pump.driftClock(-HOUR_MILLIS) }
        at(BERLIN_SPRING, 5)

        repeat(4) {
            rig.status()
            rig.minutes(5)
        }

        expectCapped("kept")
    }

    @Test
    fun `a change at midnight waits, with no clock notification, until 00 05 on both clocks, and then sets the time alone`() {
        readyBefore(SANTIAGO_AUTUMN, SANTIAGO)

        for (minutes in listOf(5L, 20, 35, 50, 60)) {
            at(SANTIAGO_AUTUMN, minutes)
            rig.status()
            expect.withMessage("time writes at ${phoneWall()}").that(timeWrites()).isEqualTo(0)
        }
        expect.withMessage("clock notification while waiting").that(clockPosts()).isEmpty()

        at(SANTIAGO_AUTUMN, 66)
        rig.status()

        expect.withMessage("time writes").that(timeWrites()).isEqualTo(1)
        expect.withMessage("date writes").that(dateWrites()).isEqualTo(0)
        expectPumpReadsPhone("after the set")
        expect.withMessage("the pump's date").that(rig.pump.clockOnPump().toLocalDate()).isEqualTo(phoneWall().toLocalDate())
        expect.withMessage("clock notification").that(clockPosts()).isEmpty()
    }

    @Test
    fun `a square bolus from the menu refuses the set and posts the clock notification, and the read after it ends sets the time`() {
        readyBefore(BERLIN_SPRING, BERLIN)
        at(BERLIN_SPRING, 2)
        expect.that(rig.pump.squareBolusOnPump(1.0, 30)).isTrue()

        val ran = rig.status()

        expect.withMessage("what ran").that(ran).contains("YpsoFollowDst")
        expect.withMessage("time writes during the bolus").that(timeWrites()).isEqualTo(0)
        expect.that(clockPosts()).containsExactly("${R.string.ypsopump_clock_behind} 60")
        val dismissed = clockDismissals()

        rig.minutes(31)
        rig.status()

        expect.withMessage("time writes").that(timeWrites()).isEqualTo(1)
        expectPumpReadsPhone("after the set")
        expect.withMessage("clock notification taken back").that(clockDismissals()).isEqualTo(dismissed + 1)
    }

    private fun notReadThenRead(unreadable: YpsoCharacteristic) {
        readyBefore(BERLIN_SPRING, BERLIN)
        at(BERLIN_SPRING, 5)
        rig.command { getPumpStatus("test") }
        expect.that(rig.runQueue(1)).containsExactly("YpsoReadHistory")
        expect.that(rig.queuedNames()).contains("YpsoFollowDst")
        expect.withMessage("clock notification before the attempt").that(clockPosts()).isEmpty()
        rig.radio.rewrite = { characteristic, _, _ -> if (characteristic == unreadable) byteArrayOf(1) else null }

        rig.runQueue()

        expect.withMessage("time writes with $unreadable not read").that(timeWrites()).isEqualTo(0)
        expect.that(clockPosts()).containsExactly("${R.string.ypsopump_clock_behind} 60")
        val dismissed = clockDismissals()

        rig.radio.rewrite = { _, _, _ -> null }
        rig.minutes(5)
        rig.status()

        expect.withMessage("time writes").that(timeWrites()).isEqualTo(1)
        expectPumpReadsPhone("after the set")
        expect.withMessage("clock notification taken back").that(clockDismissals()).isEqualTo(dismissed + 1)
    }

    @Test
    fun `a set whose history cannot be read writes nothing and posts the clock notification, and a later read sets the time`() = notReadThenRead(EVENT_COUNT)

    @Test
    fun `a set whose bolus status cannot be read writes nothing and posts the clock notification, and a later read sets the time`() = notReadThenRead(BOLUS_STATUS)

    @Test
    fun `a read of the basal program alone leads to the set`() {
        readyBefore(BERLIN_SPRING, BERLIN)
        at(BERLIN_SPRING, 5)

        rig.plugin.readScheduleNow()
        expect.that(rig.runQueue(1)).containsExactly("YpsoReadSchedule")
        expect.that(rig.queuedNames()).contains("YpsoFollowDst")
        rig.runQueue()

        expect.withMessage("time writes").that(timeWrites()).isEqualTo(1)
        expectPumpReadsPhone("after the set")
        expect.withMessage("clock notification").that(clockPosts()).isEmpty()
    }

    /** Android tells the driver of the change, and the queue runs what follows. */
    private fun told(type: TimeChangeType): List<String> {
        runBlocking { rig.plugin.timezoneOrDSTChanged(type) }
        return rig.runQueue()
    }

    @Test
    fun `the phone telling of the change leads to one set, also with no clock reading held and told twice`() {
        readyBefore(BERLIN_SPRING, BERLIN)
        at(BERLIN_SPRING, 5)
        rig.plugin.driver.basal.clockChanged()

        expect.withMessage("what ran").that(told(TimeChangeType.DSTStarted)).containsAtLeast("Status", "YpsoReadHistory", "YpsoFollowDst").inOrder()
        told(TimeChangeType.TimeChanged)

        expect.withMessage("time writes").that(timeWrites()).isEqualTo(1)
        expectPumpReadsPhone("after the set")
        expect.withMessage("clock notification").that(clockPosts()).isEmpty()
    }

    @Test
    fun `a set queued for a pump the user then set on its menu writes nothing`() {
        readyBefore(BERLIN_SPRING, BERLIN)
        at(BERLIN_SPRING, 5)
        rig.command { getPumpStatus("test") }
        expect.that(rig.runQueue(1)).containsExactly("YpsoReadHistory")
        expect.that(rig.queuedNames()).contains("YpsoFollowDst")

        expect.that(rig.pump.setClockOnPump(phoneWall())).isTrue()
        rig.runQueue()

        expect.withMessage("time writes").that(timeWrites()).isEqualTo(0)
        expect.that(posts(NotificationId.INSIGHT_DATE_TIME_UPDATED)).isEmpty()
        expectPumpReadsPhone("set on the menu")
    }

    @Test
    fun `a set whose read was due but whose write would come within 5 min of the pump's midnight writes nothing`() {
        readyBefore(BERLIN_AUTUMN, BERLIN)
        rig.phone = BERLIN_AUTUMN.toEpochMilli() + Duration.ofHours(20).plusMinutes(54).plusSeconds(30).toMillis()
        rig.command { getPumpStatus("test") }
        expect.that(rig.runQueue(1)).containsExactly("YpsoReadHistory")
        expect.that(rig.queuedNames()).contains("YpsoFollowDst")
        var advanced = false
        rig.radio.afterRead = { characteristic, _ ->
            if (characteristic == BOLUS_STATUS && !advanced) {
                advanced = true
                rig.minutes(1)
            }
        }

        rig.runQueue()

        expect.withMessage("the bolus status read moved the time").that(advanced).isTrue()
        expect.withMessage("the pump's clock").that(rig.pump.clockOnPump().toLocalTime()).isGreaterThan(LocalTime.of(23, 55))
        expect.withMessage("time writes").that(timeWrites()).isEqualTo(0)
    }

    @Test
    fun `travel from New York to Chicago in January posts the clock notification and sets nothing`() {
        readyBefore(Instant.parse("2027-01-15T15:10:00Z"), ZoneId.of("America/New_York"))
        val chicago = ZoneId.of("America/Chicago")
        rig.phoneTime.zone = { chicago }
        rig.minutes(1)

        told(TimeChangeType.TimezoneChanged)

        expect.withMessage("time writes").that(timeWrites()).isEqualTo(0)
        expect.that(clockPosts()).containsExactly("${R.string.ypsopump_clock_ahead} 60")
    }

    private companion object {

        const val FILE = "ypso_dst_plugin_test.db"
        const val MINUTE_MILLIS = 60_000L
        const val HOUR_MILLIS = 60 * MINUTE_MILLIS

        /** A row's stamp has whole seconds, and the reading that places it is taken over a read. */
        const val BOLUS_SLACK_MILLIS = 2_000L
        val RATES = List(24) { hour -> 50 + 10 * hour }
        val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")
        val BERLIN_SPRING: Instant = Instant.parse("2027-03-28T01:00:00Z")
        val BERLIN_AUTUMN: Instant = Instant.parse("2027-10-31T01:00:00Z")
        val SANTIAGO: ZoneId = ZoneId.of("America/Santiago")
        val SANTIAGO_AUTUMN: Instant = Instant.parse("2027-04-04T03:00:00Z")
    }
}
