package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.pump.ypsopump.compose.PluginFixture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class YpsoKeyReminderPluginTest {

    private val fixture = PluginFixture()

    @AfterEach
    fun tearDown() = runBlocking { fixture.stop() }

    private var now = Instant.parse("2026-12-21T12:00:00Z").toEpochMilli()

    init {
        fixture.phoneTime.now = { now }
        fixture.phoneTime.zone = { ZoneOffset.UTC }
    }

    private fun reminder(made: String, ends: String) = fixture.rh.gs(R.string.ypsopump_key_ending_soon, made, ends)

    @Test
    fun `a key 26 days old is reminded of at its check, once, with its dates, on a notification no other alert uses, and removing the pump withdraws it`() = runBlocking<Unit> {
        val text = reminder("2026-11-25 08:30", "2026-12-23 08:30")
        fixture.pairWithKey(createdAt = Instant.parse("2026-11-25T08:30:00Z").toEpochMilli())

        verify(fixture.notificationManager).post(eq(NotificationId.YPSOPUMP_KEY_ENDING), eq<String>(text), eq(NotificationLevel.NORMAL), eq<Int>(0), anyOrNull(), any(), anyOrNull())
        fixture.plugin.getPumpStatus("test")
        fixture.plugin.getPumpStatus("test")
        verify(fixture.notificationManager).post(eq(NotificationId.YPSOPUMP_KEY_ENDING), any<String>(), any(), any<Int>(), anyOrNull(), any(), anyOrNull())
        verify(fixture.notificationManager, never()).dismiss(NotificationId.YPSOPUMP_KEY_ENDING)

        fixture.plugin.removePump().join()

        verify(fixture.notificationManager).dismiss(NotificationId.YPSOPUMP_KEY_ENDING)
    }

    @Test
    fun `a day set for a key with no date is reminded of at the first status read after nine, in words with no date`() = runBlocking<Unit> {
        val text = fixture.rh.gs(R.string.ypsopump_key_reminder_day_came)
        fixture.pairWithKey()
        fixture.plugin.driver.setKeyReminderDay(LocalDate.parse("2026-12-22"))
        fixture.plugin.getPumpStatus("test")
        verify(fixture.notificationManager, never()).post(eq(NotificationId.YPSOPUMP_KEY_ENDING), any<String>(), any(), any<Int>(), anyOrNull(), any(), anyOrNull())

        now = Instant.parse("2026-12-22T09:00:00Z").toEpochMilli()
        fixture.plugin.getPumpStatus("test")

        verify(fixture.notificationManager).post(eq(NotificationId.YPSOPUMP_KEY_ENDING), eq<String>(text), eq(NotificationLevel.NORMAL), eq<Int>(0), anyOrNull(), any(), anyOrNull())
    }

    @Test
    fun `a key 24 days old is reminded of at the first status read a day later`() = runBlocking<Unit> {
        val text = reminder("2026-11-27 12:00", "2026-12-25 12:00")
        fixture.pairWithKey(createdAt = Instant.parse("2026-11-27T12:00:00Z").toEpochMilli())
        fixture.plugin.getPumpStatus("test")
        verify(fixture.notificationManager, never()).post(eq(NotificationId.YPSOPUMP_KEY_ENDING), any<String>(), any(), any<Int>(), anyOrNull(), any(), anyOrNull())

        now += 24 * 60 * 60_000L
        fixture.plugin.getPumpStatus("test")

        verify(fixture.notificationManager).post(eq(NotificationId.YPSOPUMP_KEY_ENDING), eq<String>(text), eq(NotificationLevel.NORMAL), eq<Int>(0), anyOrNull(), any(), anyOrNull())
    }
}
