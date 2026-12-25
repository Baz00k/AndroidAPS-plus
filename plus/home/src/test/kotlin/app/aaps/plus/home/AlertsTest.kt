package app.aaps.plus.home

import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test

internal class AlertsTest {

    private val everyCard = HomeCard.entries.toSet()
    private val old = Glucose.Old("62", GlucoseUnitLabel.MGDL, ageMinutes = 40, hasCgmApp = false)
    private val pumpSuspended = normalTherapy.copy(loop = normalTherapy.loop.copy(mode = LoopMode.SUSPENDED_BY_PUMP))
    private val empty = Supply(SupplyKind.RESERVOIR, null, SupplyLevel.CRITICAL, empty = true)

    private fun notification(id: NotificationId, level: NotificationLevel = NotificationLevel.URGENT, date: Long = 0) =
        AapsNotification(id, instanceKey = id.ordinal, text = id.name, level = level, date = date)

    private fun HomeState.spelledOut(id: NotificationId, level: NotificationLevel = NotificationLevel.URGENT, visible: Set<HomeCard> = everyCard) =
        copy(alerts = alerts(listOf(notification(id, level)), toFix = 0)).alertToSpellOut(visible) != null

    @Test
    fun `alerts are ordered by urgency, then the newest first`() {
        val alerts = alerts(
            listOf(
                notification(NotificationId.SCENE_ENDED, NotificationLevel.INFO, date = 9),
                notification(NotificationId.PUMP_ERROR, date = 1),
                notification(NotificationId.DISK_FULL, NotificationLevel.IMPORTANT, date = 8),
                notification(NotificationId.BOLUS_DELIVERY_FAILED, date = 2)
            ), toFix = 0
        )
        assertThat(alerts.all.map { it.id })
            .containsExactly(NotificationId.BOLUS_DELIVERY_FAILED, NotificationId.PUMP_ERROR, NotificationId.DISK_FULL, NotificationId.SCENE_ENDED).inOrder()
        assertThat(alerts.urgency).isEqualTo(AlertUrgency.URGENT)
    }

    @Test
    fun `what is to fix is not an alert`() {
        val alerts = alerts(emptyList(), toFix = 2)
        assertThat(alerts.count).isEqualTo(0)
        assertThat(alerts.urgency).isNull()
    }

    @Test
    fun `an urgent alert is spelled out unless a card says the same at this moment`() {
        val lowReservoir = normalTherapy.copy(supplies = listOf(empty))
        val cannulaFirst = normalTherapy.copy(supplies = listOf(Supply(SupplyKind.CANNULA, level = SupplyLevel.CRITICAL, age = "5d"), empty))
        assertThat(exampleHome.copy(glucose = old).spelledOut(NotificationId.BG_READINGS_MISSED)).isFalse()
        assertThat(exampleHome.spelledOut(NotificationId.BG_READINGS_MISSED)).isTrue()
        assertThat(exampleHome.copy(glucose = old.copy(ageMinutes = null)).spelledOut(NotificationId.BG_READINGS_MISSED)).isTrue()
        assertThat(exampleHome.copy(therapy = pumpSuspended).spelledOut(NotificationId.PUMP_SUSPENDED)).isFalse()
        assertThat(exampleHome.spelledOut(NotificationId.PUMP_SUSPENDED)).isTrue()
        assertThat(exampleHome.copy(therapy = lowReservoir).spelledOut(NotificationId.EQUIL_ALARM_INSULIN)).isFalse()
        assertThat(exampleHome.spelledOut(NotificationId.EQUIL_ALARM_INSULIN)).isTrue()
        assertThat(exampleHome.copy(therapy = cannulaFirst).spelledOut(NotificationId.EQUIL_ALARM_INSULIN)).isTrue()
    }

    @Test
    fun `an urgent alert whose card is out of sight is spelled out`() {
        val home = exampleHome.copy(therapy = normalTherapy.copy(supplies = listOf(empty)))
        assertThat(home.spelledOut(NotificationId.EQUIL_ALARM_INSULIN, visible = setOf(HomeCard.GLUCOSE, HomeCard.LOOP))).isTrue()
    }

    @Test
    fun `every other urgent alert is spelled out, whatever the cards show`() {
        val home = exampleHome.copy(glucose = old, therapy = pumpSuspended.copy(supplies = listOf(empty)))
        val onCards = setOf(NotificationId.BG_READINGS_MISSED, NotificationId.PUMP_SUSPENDED, NotificationId.EQUIL_ALARM_INSULIN)
        for (id in NotificationId.entries - onCards) assertWithMessage("$id").that(home.spelledOut(id)).isTrue()
    }

    @Test
    fun `no profile is spelled out only while its card is out of sight, and gives way to an alert`() {
        val none = exampleHome.copy(therapy = normalTherapy.copy(profile = ProfileState.None))
        val outOfSight = everyCard - HomeCard.PROFILE
        assertThat(none.noProfileToSpellOut(outOfSight)).isTrue()
        assertThat(none.noProfileToSpellOut(everyCard)).isFalse()
        assertThat(exampleHome.noProfileToSpellOut(outOfSight)).isFalse()
        assertThat(none.copy(therapy = none.therapy.copy(profile = ProfileState.Unknown)).noProfileToSpellOut(outOfSight)).isFalse()
        assertThat(none.copy(alerts = alerts(listOf(notification(NotificationId.PUMP_ERROR)), toFix = 0)).noProfileToSpellOut(outOfSight)).isFalse()
        assertThat(none.copy(alerts = alerts(listOf(notification(NotificationId.PUMP_ERROR, NotificationLevel.INFO)), toFix = 0)).noProfileToSpellOut(outOfSight)).isTrue()
    }

    @Test
    fun `only an urgent alert is spelled out`() {
        for (level in NotificationLevel.entries - NotificationLevel.URGENT)
            assertWithMessage("$level").that(exampleHome.spelledOut(NotificationId.PUMP_ERROR, level)).isFalse()
    }

    @Test
    fun `an alert on a card does not hide an urgent one that is not`() {
        val home = exampleHome.copy(glucose = old, alerts = alerts(listOf(notification(NotificationId.BG_READINGS_MISSED, date = 2), notification(NotificationId.PUMP_ERROR, date = 1)), 0))
        assertThat(home.alertToSpellOut(everyCard)?.id).isEqualTo(NotificationId.PUMP_ERROR)
    }
}
