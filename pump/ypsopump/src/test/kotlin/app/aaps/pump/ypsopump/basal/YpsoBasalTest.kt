package app.aaps.pump.ypsopump.basal

import app.aaps.pump.ypsopump.history.PumpClockReading
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.HistoryRow
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.SystemStatus
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The rules on what the driver holds, with the pump clock and status given as the pump would report them. */
class YpsoBasalTest {

    private var reboot: Long? = 7L
    private val basal = YpsoBasal({ reboot }, { ZoneOffset.UTC })

    /** Phone time of 2026-12-15 [hour]:[minute]:[second] UTC. */
    private fun at(hour: Int, minute: Int = 30, second: Int = 0): Long = LocalDateTime.of(2026, 12, 15, hour, minute, second).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun clock(pumpAhead: Long = 0, phone: Long = at(6)) =
        PumpClockReading(LocalDateTime.ofEpochSecond(Math.floorDiv(phone + pumpAhead, 1000L), ((phone + pumpAhead) % 1000).toInt() * 1_000_000, ZoneOffset.UTC), phone, 50)

    private fun read(rates: List<Int> = A, program: BasalProgram = BasalProgram.A, pumpAhead: Long = 0, phone: Long = at(6)) =
        basal.finished(ScheduleRead.Read(PumpSchedule(program, rates, phone, reboot!!, clock(pumpAhead, phone))), basal.begin())

    private fun profile(rates: List<Int>) = rates.mapIndexed { hour, rate -> hour * 3600 to rate / 100.0 }

    private fun status(basal: Long, percent: Long = 100, mode: PumpMode = PumpMode.RUNNING, reservoir: Reservoir = Reservoir.Level(10_000)) =
        SystemStatus(mode, reservoir, 3, basal, percent, if (percent == 100L) 0 else 30)

    private fun row(type: Int) = HistoryRow(0, type, 0, 0, 0, 1, 0)

    @Test
    fun `nothing read reports no profile set, no rate and wants a read`() {
        assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.NotRead)
        assertThat(basal.confirmedRate(3)).isNull()
        assertThat(basal.pumpHour(at(6))).isNull()
        assertThat(basal.wanted).isTrue()
    }

    @Test
    fun `a confirmed schedule equal to the profile is set, and one that differs names its hours`() {
        read()
        assertThat(basal.wanted).isFalse()
        assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.Set)
        assertThat(basal.check(profile(A.mapIndexed { hour, rate -> if (hour == 3 || hour == 20) rate + 1 else rate }))).isEqualTo(ProfileCheck.Differs(BasalProgram.A, listOf(3, 20)))
    }

    @Test
    fun `a profile rate within half a pump step matches, a rate further off does not`() {
        read()
        assertThat(basal.check(A.mapIndexed { hour, rate -> hour * 3600 to rate / 100.0 + 0.005 })).isEqualTo(ProfileCheck.Set)
        assertThat(basal.check(A.mapIndexed { hour, rate -> hour * 3600 to rate / 100.0 - 0.005 })).isEqualTo(ProfileCheck.Set)
        assertThat(basal.check(A.mapIndexed { hour, rate -> hour * 3600 to rate / 100.0 + 0.006 })).isInstanceOf(ProfileCheck.Differs::class.java)
    }

    @Test
    fun `a profile block that starts within an hour is compared with that hour`() {
        read(List(24) { 100 })
        assertThat(basal.check(listOf(0 to 1.0, 5 * 3600 + 1800 to 1.2, 6 * 3600 to 1.0))).isEqualTo(ProfileCheck.Differs(BasalProgram.A, listOf(5)))
        assertThat(basal.check(listOf(0 to 1.0, 23 * 3600 + 1800 to 0.9))).isEqualTo(ProfileCheck.Differs(BasalProgram.A, listOf(23)))
        assertThat(basal.check(listOf(3600 to 1.0))).isEqualTo(ProfileCheck.Differs(BasalProgram.A, listOf(0)))
        assertThat(basal.check(emptyList())).isEqualTo(ProfileCheck.Differs(BasalProgram.A, (0 until 24).toList()))
    }

    @Test
    fun `a pump clock more than five minutes off keeps an equal profile from being set`() {
        read(pumpAhead = 5 * 60_000L)
        assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.Set)
        read(pumpAhead = 5 * 60_000L + 1_000)
        assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.ClockOff(5))
        read(pumpAhead = -7 * 60_000L)
        assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.ClockOff(-7))
    }

    @Test
    fun `the newest clock reading counts, whether a history scan or a schedule read took it`() {
        read(phone = at(6))
        basal.scanned(emptyList(), clock(pumpAhead = 3_600_000L, phone = at(7)))
        assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.ClockOff(60))
        basal.scanned(emptyList(), clock(pumpAhead = 0, phone = at(5)))
        assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.ClockOff(60))
        read(phone = at(8))
        assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.Set)
    }

    @Test
    fun `the rate is the confirmed schedule's at the pump's hour, not the phone's`() {
        read(pumpAhead = 3 * 3_600_000L)
        assertThat(basal.pumpHour(at(10))).isEqualTo(13)
        assertThat(basal.confirmedRate(basal.pumpHour(at(10))!!)).isEqualTo(A[13])
    }

    @Test
    fun `a read that does not complete keeps the schedule held before, unconfirmed and wanted`() {
        read()
        val held = basal.schedule!!.schedule
        listOf(ScheduleRead.ChangedDuringRead("switched"), ScheduleRead.AnswerLost("lost"), ScheduleRead.NotRead("refused")).forEach { failed ->
            read()
            basal.finished(failed, basal.begin())
            assertThat(basal.schedule).isEqualTo(HeldSchedule(held, confirmed = false))
            assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.NotConfirmed)
            assertThat(basal.confirmedRate(3)).isNull()
            assertThat(basal.wanted).isTrue()
        }
        read()
        basal.finished(ScheduleRead.Abandoned, basal.begin())
        assertThat(basal.schedule?.confirmed).isTrue()
    }

    @Test
    fun `a trigger during a read keeps a read wanted after it`() {
        val began = basal.begin()
        basal.want()
        basal.finished(ScheduleRead.Read(PumpSchedule(BasalProgram.A, A, at(6), 7, clock())), began)
        assertThat(basal.schedule?.confirmed).isTrue()
        assertThat(basal.wanted).isTrue()
    }

    @Test
    fun `a pump restart after the read unconfirms the schedule and wants a read`() {
        read()
        reboot = 8
        assertThat(basal.schedule?.confirmed).isFalse()
        assertThat(basal.wanted).isTrue()
        assertThat(basal.check(profile(A))).isEqualTo(ProfileCheck.NotConfirmed)
        read()
        assertThat(basal.schedule?.confirmed).isTrue()
        assertThat(basal.wanted).isFalse()
    }

    @Test
    fun `a program change row unconfirms and wants a read, a clock change row wants one, other rows neither`() {
        read()
        basal.scanned(listOf(row(2), row(9), row(14), row(23)), clock())
        assertThat(basal.wanted).isFalse()
        basal.scanned(listOf(row(2), row(13)), clock())
        assertThat(basal.wanted).isTrue()
        assertThat(basal.schedule?.confirmed).isTrue()
        read()
        basal.scanned(listOf(row(12)), clock())
        assertThat(basal.wanted).isTrue()
        read()
        basal.scanned(listOf(row(6)), clock())
        assertThat(basal.wanted).isTrue()
        assertThat(basal.schedule?.confirmed).isFalse()
        read()
        basal.scanned(emptyList(), clock(), rowsLost = true)
        assertThat(basal.wanted).isTrue()
        assertThat(basal.schedule?.confirmed).isFalse()
    }

    @Test
    fun `a status the schedule explains triggers nothing, with or without a temporary basal, whichever way it rounds`() {
        read(List(24) { 101 })
        basal.statusRead(status(101), at(9))
        basal.statusRead(status(50, percent = 50), at(9))
        basal.statusRead(status(51, percent = 50), at(9))
        basal.statusRead(status(152, percent = 150), at(9))
        assertThat(basal.wanted).isFalse()
        basal.statusRead(status(153, percent = 150), at(9))
        assertThat(basal.wanted).isTrue()
    }

    @Test
    fun `a status the schedule does not explain at the pump's hour unconfirms it and wants a read`() {
        read(pumpAhead = 2 * 3_600_000L)
        basal.statusRead(status(A[9].toLong()), at(9))
        assertThat(basal.wanted).isTrue()
        assertThat(basal.schedule?.confirmed).isFalse()

        read(pumpAhead = 2 * 3_600_000L)
        basal.statusRead(status(A[11].toLong()), at(9))
        assertThat(basal.wanted).isFalse()
    }

    @Test
    fun `a status in Stop, at a level of 0 or unknown, or under a 0 percent temporary basal says nothing`() {
        read()
        basal.statusRead(status(0, mode = PumpMode.STOPPED), at(9))
        basal.statusRead(status(0, reservoir = Reservoir.Level(0)), at(9))
        basal.statusRead(status(0, reservoir = Reservoir.Unknown), at(9))
        basal.statusRead(status(0, percent = 0), at(9))
        assertThat(basal.wanted).isFalse()
        basal.statusRead(status(0), at(9))
        assertThat(basal.wanted).isTrue()
    }

    @Test
    fun `near a full hour of the pump's clock either hour's rate explains a status`() {
        read()
        basal.statusRead(status(A[10].toLong()), at(9, 58, 30))
        basal.statusRead(status(A[8].toLong()), at(9, 1, 30))
        assertThat(basal.wanted).isFalse()
        basal.statusRead(status(A[10].toLong()), at(9, 57, 30))
        assertThat(basal.wanted).isTrue()
    }

    @Test
    fun `a read that gives back the same schedule is not repeated for the same rate in the same hour, and is for another rate, hour or schedule`() {
        read()
        basal.statusRead(status(999), at(9))
        assertThat(basal.wanted).isTrue()
        read()
        basal.statusRead(status(999), at(9, 45))
        assertThat(basal.wanted).isFalse()
        assertThat(basal.schedule?.confirmed).isTrue()
        basal.statusRead(status(998), at(9, 50))
        assertThat(basal.wanted).isTrue()
        read()
        basal.statusRead(status(999), at(10))
        assertThat(basal.wanted).isTrue()
        read(A.map { it + 1 })
        basal.statusRead(status(999), at(9))
        assertThat(basal.wanted).isTrue()
    }

    @Test
    fun `a reset forgets the schedule and the clock and wants a read`() {
        read()
        basal.reset()
        assertThat(basal.schedule).isNull()
        assertThat(basal.pumpHour(at(9))).isNull()
        assertThat(basal.wanted).isTrue()
    }

    private class Alerts : YpsoBasalAlerts {

        val posted = mutableListOf<List<Int>>()
        var taken = 0

        override fun differs(program: BasalProgram, hours: List<Int>) {
            posted += hours
        }

        override fun matches() {
            taken++
        }
    }

    @Test
    fun `the mismatch is posted once per cause and taken back once a confirmed schedule matches or nothing is held`() {
        val alerts = Alerts()
        val board = MismatchBoard(alerts)
        board.review(ProfileCheck.Set)
        assertThat(alerts.taken).isEqualTo(0)
        board.review(ProfileCheck.Differs(BasalProgram.A, listOf(3)))
        board.review(ProfileCheck.Differs(BasalProgram.A, listOf(3)))
        board.review(ProfileCheck.NotConfirmed)
        assertThat(alerts.posted).containsExactly(listOf(3))
        board.review(ProfileCheck.Differs(BasalProgram.A, listOf(3, 4)))
        assertThat(alerts.posted).containsExactly(listOf(3), listOf(3, 4)).inOrder()
        board.review(ProfileCheck.Set)
        board.review(ProfileCheck.Set)
        assertThat(alerts.taken).isEqualTo(1)
        board.review(ProfileCheck.Differs(BasalProgram.B, listOf(1)))
        board.review(ProfileCheck.ClockOff(9))
        board.review(ProfileCheck.Differs(BasalProgram.B, listOf(1)))
        board.review(ProfileCheck.NotRead)
        assertThat(alerts.taken).isEqualTo(3)
        assertThat(alerts.posted).hasSize(4)
    }

    private companion object {

        val A = List(24) { 50 + 5 * it }
    }
}
