package app.aaps.plus.home

import androidx.compose.runtime.Immutable
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel

/** [all] is most urgent first. [toFix] counts what waits in the alerts sheet until it is solved, and is not an alert. */
@Immutable
data class Alerts(val all: List<Alert>, val toFix: Int) {

    val count: Int get() = all.size
    val urgency: AlertUrgency? get() = all.firstOrNull()?.urgency
}

@Immutable
data class Alert(val id: NotificationId, val text: String, val urgency: AlertUrgency)

/** From the worst to the best. */
enum class AlertUrgency { URGENT, WARNING, INFO }

enum class HomeCard { GLUCOSE, LOOP, PROFILE, SUPPLIES }

internal fun alerts(notifications: List<AapsNotification>, toFix: Int) = Alerts(notifications.mostUrgentFirst().map { Alert(it.id, it.text, it.level.urgency) }, toFix)

/** The alert to write out in the top row, because no card in [visible] says the same. */
internal fun HomeState.alertToSpellOut(visible: Set<HomeCard>): Alert? = alerts.all.firstOrNull { it.urgency == AlertUrgency.URGENT && cardShowing(it.id) !in visible }

/** Whether the top row says that no profile is active, because its card is not among the [visible] ones. An alert goes first. */
internal fun HomeState.noProfileToSpellOut(visible: Set<HomeCard>): Boolean =
    therapy.profile == ProfileState.None && HomeCard.PROFILE !in visible && alertToSpellOut(visible) == null

/** The same for a loop that needs the user. */
internal fun HomeState.loopToSpellOut(visible: Set<HomeCard>): LoopState? = therapy.loop.takeIf { it.needsAttention && HomeCard.LOOP !in visible }

/** Of equal ones the newest is first: it is the one that sounds. */
internal fun List<AapsNotification>.mostUrgentFirst(): List<AapsNotification> =
    sortedWith(compareBy<AapsNotification> { it.level.priority }.thenByDescending { it.date })

internal val NotificationLevel.urgency: AlertUrgency
    get() = when (this) {
        NotificationLevel.URGENT       -> AlertUrgency.URGENT

        NotificationLevel.IMPORTANT,
        NotificationLevel.NORMAL       -> AlertUrgency.WARNING

        NotificationLevel.LOW,
        NotificationLevel.INFO,
        NotificationLevel.ANNOUNCEMENT -> AlertUrgency.INFO
    }

/**
 * An id is enough only together with what the card shows now. Nightscout's alarms are left out: one id stands for low,
 * high and missing glucose.
 */
private fun HomeState.cardShowing(id: NotificationId): HomeCard? = when (id) {
    NotificationId.BG_READINGS_MISSED  -> HomeCard.GLUCOSE.takeIf { glucose is Glucose.None || (glucose as? Glucose.Old)?.ageMinutes != null }
    NotificationId.PUMP_SUSPENDED      -> HomeCard.LOOP.takeIf { therapy.loop.mode == LoopMode.SUSPENDED_BY_PUMP }
    // The card names only the first supply.
    NotificationId.EQUIL_ALARM_INSULIN -> HomeCard.SUPPLIES.takeIf { therapy.supplies.firstOrNull()?.let { it.kind == SupplyKind.RESERVOIR && it.level != SupplyLevel.OK } == true }
    else                               -> null
}
