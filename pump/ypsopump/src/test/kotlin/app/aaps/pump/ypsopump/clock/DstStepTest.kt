package app.aaps.pump.ypsopump.clock

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** The zones' transitions as the time zone database gives them; the pump's clock as wall time with no zone. */
class DstStepTest {

    private fun step(pump: String, phone: Instant, zone: ZoneId = BERLIN): DstStep = DstStep.of(LocalDateTime.parse(pump), phone.toEpochMilli(), zone)

    @Test
    fun `10 min after the spring change the pump on the old time, or 4 min from it, is due, and right or 2 h off is not`() {
        val phone = SPRING + TEN_MINUTES
        assertThat(step("2027-03-28T02:10", phone)).isEqualTo(DstStep.Due(SPRING))
        assertThat(step("2027-03-28T02:14", phone)).isEqualTo(DstStep.Due(SPRING))
        assertThat(step("2027-03-28T03:10", phone)).isEqualTo(DstStep.NotDue)
        assertThat(step("2027-03-28T05:10", phone)).isEqualTo(DstStep.NotDue)
    }

    @Test
    fun `10 min after the autumn change the pump on the old time, or 4 min from it, is due, and right or 2 h off is not`() {
        val phone = AUTUMN + TEN_MINUTES
        assertThat(step("2027-10-31T03:10", phone)).isEqualTo(DstStep.Due(AUTUMN))
        assertThat(step("2027-10-31T03:06", phone)).isEqualTo(DstStep.Due(AUTUMN))
        assertThat(step("2027-10-31T02:10", phone)).isEqualTo(DstStep.NotDue)
        assertThat(step("2027-10-31T00:10", phone)).isEqualTo(DstStep.NotDue)
    }

    @Test
    fun `at the change's own instant the pump on the old time is due`() {
        assertThat(step("2027-03-28T02:00", SPRING)).isEqualTo(DstStep.Due(SPRING))
        assertThat(step("2027-10-31T03:00", AUTUMN)).isEqualTo(DstStep.Due(AUTUMN))
    }

    @Test
    fun `25 h after the change the pump on the old time is not due`() {
        assertThat(step("2027-03-29T03:00", SPRING + Duration.ofHours(25))).isEqualTo(DstStep.NotDue)
        assertThat(step("2027-11-01T03:00", AUTUMN + Duration.ofHours(25))).isEqualTo(DstStep.NotDue)
    }

    @Test
    fun `the evening before the spring change a pump set ahead by hand is not due`() {
        assertThat(step("2027-03-27T23:05", Instant.parse("2027-03-27T21:05:00Z"))).isEqualTo(DstStep.NotDue)
    }

    @Test
    fun `a zone whose last change was years ago leaves a pump an hour ahead not due`() {
        assertThat(step("2026-12-21T07:00", Instant.parse("2026-12-21T12:00:00Z"), ZoneId.of("America/Mexico_City"))).isEqualTo(DstStep.NotDue)
    }

    @Test
    fun `a change at midnight waits while the dates differ and is due from 00 05 on both clocks`() {
        val santiago = ZoneId.of("America/Santiago")
        val change = Instant.parse("2027-04-04T03:00:00Z")
        assertThat(step("2027-04-04T00:10", change + TEN_MINUTES, santiago)).isEqualTo(DstStep.Waiting(change))
        assertThat(step("2027-04-04T01:06", change + Duration.ofMinutes(66), santiago)).isEqualTo(DstStep.Due(change))
    }

    private companion object {

        val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")
        val SPRING: Instant = Instant.parse("2027-03-28T01:00:00Z")
        val AUTUMN: Instant = Instant.parse("2027-10-31T01:00:00Z")
        val TEN_MINUTES: Duration = Duration.ofMinutes(10)
    }
}
