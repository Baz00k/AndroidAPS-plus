package app.aaps.plus.home

import app.aaps.core.data.model.RM
import app.aaps.core.interfaces.navigation.ElementCategory
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.ui.compose.icons.IcAutomation
import app.aaps.ui.compose.main.QuickWizardItem
import app.aaps.ui.compose.quickLaunch.QuickLaunchAction
import app.aaps.ui.compose.quickLaunch.ResolvedQuickLaunchItem
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

internal class HomeEntriesTest {

    private val lunch = ResolvedQuickLaunchItem(QuickLaunchAction.QuickWizardAction("lunch"), "Lunch", IcAutomation)
    private val scene = ResolvedQuickLaunchItem(QuickLaunchAction.SceneAction("sport"), "Sport", IcAutomation)
    private val automation = ResolvedQuickLaunchItem(QuickLaunchAction.AutomationAction("remind"), "Remind me", IcAutomation)

    private val catalog = ActionCatalog(supported = homeElements.toSet())
    private val ready = ActionConditions(profileActive = true, runningMode = RM.Mode.CLOSED_LOOP, pumpInitialized = true, pumpSuspended = false)

    private fun actions(
        catalog: ActionCatalog = this.catalog,
        moment: ActionMoment = quietMoment,
        bar: List<String> = barFromJson(HomeStringKey.BarActions.defaultValue)
    ) = HomeActions(homeEntries(catalog, moment), bar)

    private fun HomeActions.entry(key: String) = entries.single { it.key == key }
    private fun HomeActions.moreKeys() = more.values.flatten().map { it.key }
    private fun availability(entry: HomeEntry, conditions: ActionConditions = ready) = exampleHome.copy(conditions = conditions).availabilityOf(entry)

    @Test
    fun `the bar holds the calculator until the user chooses`() {
        assertThat(actions().bar.map { it.opens }).containsExactly(EntryTarget.Launch(QuickLaunchAction.StaticAction(ElementType.BOLUS_WIZARD)))
    }

    @Test
    fun `everything upstream's sheets open has an entry`() {
        val inSheets = setOf(ElementCategory.TREATMENT, ElementCategory.CGM, ElementCategory.MANAGEMENT, ElementCategory.CAREPORTAL, ElementCategory.DEVICE, ElementCategory.BASAL)
        // A scene is started by its own entry, and only a client is paired with a master.
        val elsewhere = setOf(ElementType.SCENE, ElementType.PAIR_WITH_MASTER)
        assertThat(homeElements).containsAtLeastElementsIn(ElementType.entries.filter { it.category in inSheets } - elsewhere)
    }

    @Test
    fun `no two actions look the same`() {
        val cgmApps = setOf("cgm_xdrip", "cgm_dex")
        val sameIcon = actions().entries.filterNot { it.key in cgmApps }.groupBy { it.icon }.values.filter { it.size > 1 }
        assertThat(sameIcon.map { same -> same.map { it.key } }).isEmpty()
    }

    @Test
    fun `more leaves out what home shows in one tap`() {
        assertThat(actions().moreKeys()).containsNoneOf("insulin", "carbs", "temp_target_management", "running_mode", "profile_management", "bolus_wizard")
        assertThat(actions(bar = emptyList()).moreKeys()).contains("bolus_wizard")
    }

    @Test
    fun `what the pump cannot do is absent, and what it cannot do now is off`() {
        val noExtended = actions(catalog.copy(supported = catalog.supported - ElementType.EXTENDED_BOLUS))
        assertThat(noExtended.moreKeys()).doesNotContain("extended_bolus")
        assertThat(availability(actions().entry("extended_bolus"), ready.copy(runningMode = RM.Mode.DISCONNECTED_PUMP))).isEqualTo(Availability.Off(OffReason.PUMP_DISCONNECTED))
    }

    @Test
    fun `an app of the glucose source that is not installed is off and not offered elsewhere`() {
        val catalog = ActionCatalog(supported = setOf(ElementType.CGM_XDRIP), missingCgmApps = setOf(ElementType.CGM_XDRIP))
        assertThat(availability(actions(catalog).entry("cgm_xdrip"))).isEqualTo(Availability.Off(OffReason.CGM_APP_MISSING))
        assertThat(catalog.cgmApp).isNull()

        val installed = catalog.copy(missingCgmApps = emptySet())
        assertThat(availability(actions(installed).entry("cgm_xdrip"))).isEqualTo(Availability.On)
        assertThat(installed.cgmApp).isEqualTo(ElementType.CGM_XDRIP)
    }

    @Test
    fun `simple mode hides what upstream hides in it, also from the bar`() {
        val simple = actions(moment = quietMoment.copy(simpleMode = true), bar = listOf("temp_basal", "sensor_insert"))
        assertThat(simple.moreKeys()).containsNoneOf("temp_basal", "extended_bolus", "bg_check", "note", "exercise", "question", "announcement")
        assertThat(simple.bar.map { it.key }).containsExactly("sensor_insert")
    }

    @Test
    fun `a running temporary basal or extended bolus is cancelled from the same place`() {
        val running = actions(moment = quietMoment.copy(tempBasalRuns = true, extendedBolusRuns = true), bar = listOf("temp_basal", "extended_bolus"))
        assertThat(running.bar.map { it.opens }).containsExactly(EntryTarget.CancelTempBasal, EntryTarget.CancelExtendedBolus).inOrder()
        assertThat(availability(running.bar[1], ready.copy(runningMode = RM.Mode.SUPER_BOLUS))).isEqualTo(Availability.On)
    }

    @Test
    fun `a quick wizard gives upstream's reason, but a missing pump comes first`() {
        val limited = QuickWizardItem("lunch", "Lunch", detail = "40 g", disabledReason = "Carbs limited by constraints")
        val entry = actions(catalog.copy(quickWizards = listOf(lunch)), quietMoment.copy(quickWizards = listOf(limited))).entry("quick_wizard:lunch")
        assertThat((availability(entry) as Availability.Refused).why).isEqualTo("Carbs limited by constraints")
        assertThat(availability(entry, ready.copy(runningMode = RM.Mode.DISCONNECTED_PUMP))).isEqualTo(Availability.Off(OffReason.PUMP_DISCONNECTED))
    }

    @Test
    fun `a quick wizard with carbs only needs no pump`() {
        val snack = QuickWizardItem("lunch", "Lunch", detail = "40 g", isEnabled = true, mode = 2)
        val entry = actions(catalog.copy(quickWizards = listOf(lunch)), quietMoment.copy(quickWizards = listOf(snack))).entry("quick_wizard:lunch")
        assertThat(availability(entry, ready.copy(profileActive = false, runningMode = RM.Mode.DISCONNECTED_PUMP))).isEqualTo(Availability.On)
    }

    @Test
    fun `a quick wizard outside its hours leaves more but keeps its place in the bar`() {
        val actions = actions(catalog.copy(quickWizards = listOf(lunch)), bar = listOf("quick_wizard:lunch", "bolus_wizard"))
        assertThat(actions.moreKeys()).doesNotContain("quick_wizard:lunch")
        assertThat(actions.bar.map { it.key }).containsExactly("quick_wizard:lunch", "bolus_wizard").inOrder()
        assertThat(availability(actions.bar[0])).isEqualTo(Availability.Off(OffReason.OUTSIDE_HOURS))
    }

    @Test
    fun `scenes and automations wait for a running loop, automations also for their conditions`() {
        val some = catalog.copy(scenes = listOf(scene), automations = listOf(automation), runnableAutomations = setOf("remind"))
        for (key in listOf("scene:sport", "automation:remind")) {
            assertThat(availability(actions(some).entry(key))).isEqualTo(Availability.On)
            assertThat(availability(actions(some).entry(key), ready.copy(runningMode = RM.Mode.SUSPENDED_BY_USER))).isEqualTo(Availability.Off(OffReason.LOOP_SUSPENDED))
        }
        assertThat(availability(actions(some.copy(runnableAutomations = emptySet())).entry("automation:remind"))).isEqualTo(Availability.Off(OffReason.CONDITIONS_NOT_MET))
    }

    @Test
    fun `an ongoing scene waits for a running loop, but a running one is changed with the loop off`() {
        val suspended = ready.copy(runningMode = RM.Mode.SUSPENDED_BY_USER)
        val known = catalog.copy(ongoingSceneMeaning = "Change the target for a while")
        val start = actions(known).entry(ONGOING_SCENE_KEY)
        assertThat(start.name).isEqualTo(EntryName.Fixed(R.string.home_entry_ongoing_scene))
        assertThat(start.detail).isEqualTo("Change the target for a while")
        assertThat(availability(start)).isEqualTo(Availability.On)
        assertThat(availability(start, suspended)).isEqualTo(Availability.Off(OffReason.LOOP_SUSPENDED))
        assertThat(availability(start, ready.copy(profileActive = false))).isEqualTo(Availability.Off(OffReason.NO_PROFILE))

        val change = actions(known, quietMoment.copy(runningScene = RunningScene("Sport", startedAt = 0, minutesLeft = 30))).entry(ONGOING_SCENE_KEY)
        assertThat(change.name).isEqualTo(EntryName.Fixed(R.string.home_entry_change_scene))
        assertThat(change.detail).isEqualTo("Sport")
        assertThat(availability(change, suspended)).isEqualTo(Availability.On)
        assertThat(change.opens).isEqualTo(start.opens)

        val end = actions(known, quietMoment.copy(runningScene = RunningScene("Sport", startedAt = 0, minutesLeft = 30, canChange = false))).entry(ONGOING_SCENE_KEY)
        assertThat(end.name).isEqualTo(EntryName.Fixed(R.string.home_entry_end_scene))
        assertThat(availability(end, ready.copy(profileActive = false))).isEqualTo(Availability.On)
    }

    @Test
    fun `more leads to temporary targets and profiles while the cards open the scene`() {
        assertThat(actions(moment = quietMoment.copy(runningScene = RunningScene("Sport", startedAt = 0, minutesLeft = null))).moreKeys()).containsAtLeast("temp_target_management", "profile_management")
    }

    @Test
    fun `a deleted entry leaves the bar and makes room`() {
        val stored = barFromJson(barToJson(listOf("scene:sport", "bolus_wizard", "note", "carbs")))
        assertThat(actions(catalog.copy(scenes = listOf(scene)), bar = stored).barIsFull).isTrue()

        val afterwards = actions(bar = stored)
        assertThat(afterwards.bar.map { it.key }).containsExactly("bolus_wizard", "note", "carbs").inOrder()
        assertThat(actions(bar = afterwards.with("fill")).bar.map { it.key }).containsExactly("bolus_wizard", "note", "carbs", "fill").inOrder()
    }

    @Test
    fun `the bar takes four actions in the user's order`() {
        val full = actions(bar = listOf("note", "carbs", "fill", "bolus_wizard"))
        assertThat(full.with("exercise")).containsExactly("note", "carbs", "fill", "bolus_wizard").inOrder()
        assertThat(full.moved("bolus_wizard", -1)).containsExactly("note", "carbs", "bolus_wizard", "fill").inOrder()
        assertThat(full.moved("note", -1)).containsExactly("note", "carbs", "fill", "bolus_wizard").inOrder()
        assertThat(full.without("carbs")).containsExactly("note", "fill", "bolus_wizard").inOrder()
    }

    @Test
    fun `an entry that is hidden for now keeps its place while the bar is changed`() {
        val now = actions(bar = listOf("note", "scene:sport", "carbs", "fill"))
        assertThat(now.moved("carbs", -1)).containsExactly("carbs", "note", "scene:sport", "fill").inOrder()
        assertThat(now.moved("note", 1)).containsExactly("scene:sport", "carbs", "note", "fill").inOrder()
        assertThat(now.without("carbs")).containsExactly("note", "scene:sport", "fill").inOrder()
        assertThat(now.with("bolus_wizard")).containsExactly("note", "scene:sport", "carbs", "fill", "bolus_wizard").inOrder()
    }

    @Test
    fun `an unreadable choice gives the calculator, an empty one stays empty`() {
        assertThat(actions(bar = barFromJson("{oops")).bar.map { it.key }).containsExactly("bolus_wizard")
        assertThat(actions(bar = barFromJson("[]")).bar).isEmpty()
    }
}
