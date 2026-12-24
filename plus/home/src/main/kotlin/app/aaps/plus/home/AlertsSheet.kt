package app.aaps.plus.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.ui.compose.notificationsSheet.toDescription
import app.aaps.core.ui.compose.stringResource as upstreamString

/** Stays in the alerts sheet until it is solved. [onOpen] is null when it has no screen. */
internal class ToFix(val label: String, val detail: String, val icon: ImageVector, val onOpen: (() -> Unit)?)

@Composable
internal fun AlertsSheet(
    notifications: List<AapsNotification>,
    toFix: List<ToFix>,
    onDismissNotification: (AapsNotification) -> Unit,
    onNotificationActionClick: (AapsNotification) -> Unit,
    onDismiss: () -> Unit
) {
    val title = if (notifications.isEmpty()) stringResource(R.string.home_no_alerts) else pluralStringResource(R.plurals.home_alerts, notifications.size, notifications.size)
    SheetFrame(title, onDismiss) {
        AlertsList(notifications, toFix, onDismissNotification, onNotificationActionClick, onLeave = onDismiss)
    }
}

@Composable
internal fun AlertsList(
    notifications: List<AapsNotification>,
    toFix: List<ToFix>,
    onDismissNotification: (AapsNotification) -> Unit,
    onNotificationActionClick: (AapsNotification) -> Unit,
    onLeave: () -> Unit
) {
    if (notifications.isNotEmpty()) SheetGroup {
        for (notification in notifications.mostUrgentFirst()) key(notification.id, notification.instanceKey) {
            AlertItem(notification, onDismissNotification, onNotificationActionClick)
        }
    }
    if (toFix.isEmpty()) return
    SheetHeading(stringResource(R.string.home_to_fix))
    SheetGroup {
        for (item in toFix) Notice(item.icon, homeColors.warning, item.label, item.detail) {
            item.onOpen?.let { open ->
                WordButton(stringResource(R.string.home_open)) {
                    onLeave()
                    open()
                }
            }
        }
    }
}

@Composable
private fun AlertItem(notification: AapsNotification, onDismiss: (AapsNotification) -> Unit, onActionClick: (AapsNotification) -> Unit) {
    val urgency = notification.level.urgency
    val lines = notification.text.trim().split('\n', limit = 2)
    Notice(
        icon = urgency.icon,
        tint = urgency.color,
        title = lines.first(),
        detail = lines.getOrNull(1)?.trim(),
        time = LocalDateUtil.current.timeString(notification.date),
        state = notification.level.toDescription()?.let { upstreamString(it) }
    ) {
        // An alert with actions has no plain Dismiss, as upstream: that would drop a pump's alarm without confirming it.
        if (notification.actions.isEmpty()) WordButton(upstreamString(CoreUiStrings.dismiss)) { onDismiss(notification) }
        for (action in notification.actions) WordButton(upstreamString(action.buttonText)) {
            action.action()
            onActionClick(notification)
            onDismiss(notification)
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun Notice(icon: ImageVector, tint: Color, title: String, detail: String?, time: String? = null, state: String? = null, buttons: @Composable () -> Unit) = SheetItem {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.padding(top = 12.dp)) {
        Row(Modifier.padding(horizontal = HomeGrid.tilePadding), horizontalArrangement = Arrangement.spacedBy(HomeGrid.tilePadding)) {
            ItemIcon(icon, tint)
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { if (state != null) stateDescription = state }) {
                Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
                    Text(title, style = nameStyle.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f).alignByBaseline())
                    if (time != null && !isBigText) Text(time, style = labelStyle, color = quiet, maxLines = 1, modifier = Modifier.alignByBaseline())
                }
                val more = listOfNotNull(detail, time.takeIf { isBigText }).joinToString("\n")
                if (more.isNotEmpty()) Text(more, style = labelStyle, color = quiet)
            }
        }
        FlowRow(Modifier.align(Alignment.End)) { buttons() }
    }
}
