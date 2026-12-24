package app.aaps.plus.home.shots.variants.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.ui.CoreUiStrings
import app.aaps.plus.home.ActionBarSection
import app.aaps.plus.home.AlertsList
import app.aaps.plus.home.AutomaticBolus
import app.aaps.plus.home.Availability
import app.aaps.plus.home.EntryGroup
import app.aaps.plus.home.EntryName
import app.aaps.plus.home.EntryTarget
import app.aaps.plus.home.HomeActions
import app.aaps.plus.home.HomeContent
import app.aaps.plus.home.HomeEntry
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.InsulinDetails
import app.aaps.plus.home.InsulinParts
import app.aaps.plus.home.MoreItem
import app.aaps.plus.home.OffReason
import app.aaps.plus.home.R
import app.aaps.plus.home.SheetFrame
import app.aaps.plus.home.SuppliesList
import app.aaps.plus.home.Supply
import app.aaps.plus.home.SupplyChange
import app.aaps.plus.home.SupplyKind
import app.aaps.plus.home.SupplyLevel
import app.aaps.plus.home.ToFix
import app.aaps.plus.home.alerts
import app.aaps.plus.home.color
import app.aaps.plus.home.graph.GraphChoices
import app.aaps.plus.home.graph.GraphSection
import app.aaps.plus.home.graph.LaneKind
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.homeText
import app.aaps.plus.home.icon
import app.aaps.plus.home.largeText
import app.aaps.plus.home.shots.HomeVariant
import app.aaps.plus.home.shots.at
import app.aaps.plus.home.shots.variants.calm.Grid4

/** Each sheet over home, after the variant it lies on: `grid4-more`. `now-more` is the present look with the same contents. */
internal val sheetVariants: Map<String, HomeVariant> = buildMap {
    fun both(name: String, calm: @Composable (HomeState) -> Unit, present: (@Composable (HomeState) -> Unit)?) {
        put("grid4-$name") { state, callbacks, graph ->
            Grid4(state, callbacks, graph)
            calm(state.withExamples())
        }
        if (present != null) put("now-$name") { state, callbacks, graph ->
            HomeContent(state, callbacks) { room -> graph.Present(room) }
            present(state.withExamples())
        }
    }
    both("more", { CalmMoreSheet(it, attention, {}, {}, {}) }, present = null)
    both("alerts", { CalmAlertsSheet(notifications, toFix, {}, {}, {}) }) { PresentSheet("4 alerts") { AlertsList(notifications, toFix, {}, {}, {}) } }
    both("insulin", { CalmInsulinSheet(InsulinParts(it.insulinOnBoard!! - 0.45, 0.45), it.automaticBolus as? AutomaticBolus.Running, {}, {}) }) {
        PresentSheet(stringResource(R.string.home_entry_insulin_on_board)) { InsulinDetails(InsulinParts(it.insulinOnBoard!! - 0.45, 0.45), it.automaticBolus) {} }
    }
    both("supplies", { CalmSuppliesSheet(supplies, {}, {}) }) { PresentSheet(stringResource(R.string.home_supplies)) { SuppliesList(supplies, { Availability.On }) {} } }
    both("customize", { CalmCustomizeSheet(it, graph = null) {} }) { PresentSheet(stringResource(R.string.home_customize_title), tab = 0) { ActionBarSection(it) {} } }
    both("customize-graph", { CalmCustomizeSheet(it, choices) {} }) { PresentSheet(stringResource(R.string.home_customize_title), tab = 1) { GraphSection(choices) {} } }
}

private val choices = GraphChoices(lanes = listOf(LaneKind.IOB, LaneKind.COB))

private val attention = listOf(MoreItem("Objectives", HomeIcons.Objectives, "3 of 10 completed") {})

private val toFix = listOf(ToFix("Permissions", "Some are missing. The loop may stop.", Icons.Filled.GppMaybe) {})

private val notifications = listOf(
    AapsNotification(NotificationId.PUMP_UNREACHABLE, 1, "Pump unreachable\nNo connection for 15 min", NotificationLevel.URGENT, at(-3)),
    AapsNotification(NotificationId.PUMP_WARNING, 2, "Pump battery low", NotificationLevel.NORMAL, at(-41)),
    AapsNotification(
        NotificationId.SENSOR_CHANGE_DETECTED, 3, "Sensor change detected\nLog it, so that home shows its age", NotificationLevel.NORMAL, at(-95),
        actions = listOf(NotificationAction(CoreUiStrings.snooze) {}, NotificationAction(CoreUiStrings.dismiss) {})
    ),
    AapsNotification(NotificationId.PROFILE_SET_OK, 4, "Activity target ended", NotificationLevel.INFO, at(-130))
)

private val supplies = listOf(
    Supply(SupplyKind.RESERVOIR, "12 U", SupplyLevel.CRITICAL, R.string.home_almost_empty, SupplyChange.FILL),
    Supply(SupplyKind.CANNULA, "3d4h", SupplyLevel.CRITICAL, R.string.home_overdue, SupplyChange.CANNULA, delivered = "142 U"),
    Supply(SupplyKind.SENSOR, "9d20h", SupplyLevel.WARNING, R.string.home_due_soon, SupplyChange.SENSOR),
    Supply(SupplyKind.INSULIN, "18h", change = SupplyChange.INSULIN),
    Supply(SupplyKind.PUMP_BATTERY, "64%", change = SupplyChange.PUMP_BATTERY)
)

private fun HomeState.withExamples(): HomeState {
    fun quick(name: String, icon: ImageVector, detail: String, refusal: Availability? = null) = HomeEntry("quick:$name", EntryGroup.QUICK, EntryName.Given(name), icon, EntryTarget.Search, detail, refusal = refusal)
    val quick = listOf(
        quick("Lunch", HomeIcons.QuickWizard, "40 g · 3.20 U"),
        quick("Late snack", HomeIcons.QuickWizard, "15 g", Availability.Off(OffReason.OUTSIDE_HOURS)),
        quick("Exercise", HomeIcons.Exercise, "Scene, 1 h"),
        quick("Pre-meal reminder", HomeIcons.Automation, "Automation"),
        quick("Activity", HomeIcons.Target, "140 mg/dL, 1 h 30 min")
    )
    return copy(actions = HomeActions(quick + actions.entries, actions.bar.map { it.key }))
}

/** As SheetFrame, whose window the pictures cannot show. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresentSheet(title: String, tab: Int? = null, content: @Composable ColumnScope.() -> Unit) =
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)).statusBarsPadding(), contentAlignment = Alignment.BottomCenter) {
        Surface(shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), color = homeColors.page, contentColor = MaterialTheme.colorScheme.onSurface) {
            Column {
                BottomSheetDefaults.DragHandle(Modifier.align(Alignment.CenterHorizontally))
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = homeText(largeText(18, 0.6f), FontWeight.Medium), modifier = Modifier.weight(1f))
                    IconButton({}) { Icon(Icons.Filled.Close, contentDescription = null) }
                }
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
                    if (tab != null) SecondaryTabRow(tab, containerColor = Color.Transparent) {
                        for ((i, name) in listOf(R.string.home_customize_bar_tab, R.string.home_customize_graph_tab).withIndex()) Tab(
                            selected = tab == i, onClick = {}, selectedContentColor = MaterialTheme.colorScheme.primary, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ) { Text(stringResource(name), style = homeText(14.sp, FontWeight.Medium), modifier = Modifier.padding(vertical = 14.dp)) }
                    }
                    content()
                }
            }
        }
    }
