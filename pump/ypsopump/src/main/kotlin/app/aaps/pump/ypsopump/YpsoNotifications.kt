package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.pump.ypsopump.basal.text
import app.aaps.pump.ypsopump.clock.PhoneTime
import app.aaps.pump.ypsopump.driver.YpsoAlerts
import app.aaps.pump.ypsopump.driver.YpsoProblem
import app.aaps.pump.ypsopump.history.HistoryProblem
import app.aaps.pump.ypsopump.history.YpsoHistoryAlerts
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class YpsoNotifications(
    private val rh: ResourceHelper,
    private val notificationManager: NotificationManager,
    private val uiInteraction: UiInteraction,
    private val phoneTime: PhoneTime,
    private val problem: () -> YpsoProblem?
) : YpsoAlerts, YpsoHistoryAlerts {

    override fun keyRejected() {
        notificationManager.post(
            NotificationId.PUMP_ERROR, rh.gs(R.string.ypsopump_key_rejected), validMinutes = 0, sound = AlarmSound.ALARM,
            validityCheck = { problem() == YpsoProblem.KEY_REJECTED }
        )
    }

    override fun bondLost() {
        notificationManager.post(
            NotificationId.DEVICE_NOT_PAIRED, rh.gs(R.string.ypsopump_bond_lost), NotificationLevel.URGENT, validMinutes = 0, sound = AlarmSound.ALARM,
            validityCheck = { problem() == YpsoProblem.BOND_LOST }
        )
    }

    override fun unsupported() {
        notificationManager.post(NotificationId.UNSUPPORTED_FIRMWARE, rh.gs(R.string.ypsopump_unsupported), validMinutes = 0)
    }

    override fun notReachedOnRemoval() {
        notificationManager.post(NotificationId.YPSOPUMP_REMOVED_NOT_REACHED, rh.gs(R.string.ypsopump_removed_not_reached), validMinutes = 0)
    }

    override fun cartridgeEmpty() {
        uiInteraction.runAlarm(rh.gs(R.string.ypsopump_cartridge_empty), rh.gs(R.string.ypsopump_cartridge_empty_title), AlarmSound.ALARM)
    }

    override fun keyEndingSoon(createdAt: Long, endsAt: Long) {
        val text = rh.gs(R.string.ypsopump_key_ending_soon, dayAndTime(createdAt), dayAndTime(endsAt))
        notificationManager.post(NotificationId.YPSOPUMP_KEY_ENDING, text, validMinutes = 0)
    }

    override fun keyReminderDayCame() {
        notificationManager.post(NotificationId.YPSOPUMP_KEY_ENDING, rh.gs(R.string.ypsopump_key_reminder_day_came), validMinutes = 0)
    }

    override fun keyEndingSoonWithdrawn() = notificationManager.dismiss(NotificationId.YPSOPUMP_KEY_ENDING)

    override fun accountingIncomplete(problems: Set<HistoryProblem>) {
        val causes = problems.sortedBy { it.ordinal }.joinToString("\n") { rh.gs(problemText(it)) }
        notificationManager.post(NotificationId.PUMP_SYNC_ERROR, rh.gs(R.string.ypsopump_history_incomplete, causes), NotificationLevel.IMPORTANT, validMinutes = 0)
    }

    override fun accountingComplete() = notificationManager.dismiss(NotificationId.PUMP_SYNC_ERROR)

    override fun pumpClockOff(minutes: Long) {
        val text = if (minutes >= 0) rh.gs(R.string.ypsopump_clock_ahead, minutes) else rh.gs(R.string.ypsopump_clock_behind, -minutes)
        notificationManager.post(NotificationId.PUMP_WARNING, text, validMinutes = 0)
    }

    override fun pumpClockRight() = notificationManager.dismiss(NotificationId.PUMP_WARNING)

    fun clockFollowed(from: LocalDateTime, to: LocalDateTime) {
        val text = rh.gs(R.string.ypsopump_clock_followed, from.format(TIME_FORMAT), to.format(TIME_FORMAT))
        notificationManager.post(NotificationId.INSIGHT_DATE_TIME_UPDATED, text, validMinutes = 60)
    }

    private fun problemText(problem: HistoryProblem): Int = when (problem) {
        HistoryProblem.GENERATION_CHANGED     -> R.string.ypsopump_history_generation_changed
        HistoryProblem.BOLUS_BELOW_ANCHOR     -> R.string.ypsopump_history_bolus_below_anchor
        HistoryProblem.ROW_WITHOUT_TIME       -> R.string.ypsopump_history_row_without_time
        HistoryProblem.UNREADABLE_ROW         -> R.string.ypsopump_history_unreadable_row
        HistoryProblem.ROW_NOT_TAKEN          -> R.string.ypsopump_history_row_not_taken
        HistoryProblem.NOT_READ               -> R.string.ypsopump_history_not_read
        HistoryProblem.NOT_READ_AFTER_RESTART -> R.string.ypsopump_history_not_read_after_restart
    }

    private fun dayAndTime(millis: Long): String = Instant.ofEpochMilli(millis).atZone(phoneTime.zone()).format(DAY_TIME_FORMAT)

    private companion object {

        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        val DAY_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}
