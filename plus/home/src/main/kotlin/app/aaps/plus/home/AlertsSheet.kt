package app.aaps.plus.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.sp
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
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (notification in notifications.mostUrgentFirst()) key(notification.id, notification.instanceKey) {
            AlertCard(notification, onDismissNotification, onNotificationActionClick)
        }
    }
    if (toFix.isEmpty()) return
    SheetHeading(stringResource(R.string.home_to_fix))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (item in toFix) ItemCard(item.icon, homeColors.warning, item.label, item.detail) {
            item.onOpen?.let { open ->
                ItemButton(stringResource(R.string.home_open)) {
                    onLeave()
                    open()
                }
            }
        }
    }
}

@Composable
private fun AlertCard(notification: AapsNotification, onDismiss: (AapsNotification) -> Unit, onActionClick: (AapsNotification) -> Unit) {
    val urgency = notification.level.urgency
    val lines = notification.text.trim().split('\n', limit = 2)
    val time = LocalDateUtil.current.timeString(notification.date)
    ItemCard(
        icon = urgency.icon,
        tint = urgency.color,
        title = lines.first(),
        detail = listOfNotNull(lines.getOrNull(1)?.trim(), time).joinToString("\n"),
        state = notification.level.toDescription()?.let { upstreamString(it) }
    ) {
        // An alert with actions has no plain Dismiss, as upstream: that would drop a pump's alarm without confirming it.
        if (notification.actions.isEmpty()) ItemButton(upstreamString(CoreUiStrings.dismiss)) { onDismiss(notification) }
        for (action in notification.actions) ItemButton(upstreamString(action.buttonText)) {
            action.action()
            onActionClick(notification)
            onDismiss(notification)
        }
    }
}

@Composable
private fun ItemCard(icon: ImageVector, tint: Color, title: String, detail: String, state: String? = null, buttons: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = homeColors.card,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, homeColors.cardEdge),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp)) {
            Row(
                modifier = Modifier
                    .padding(end = 12.dp)
                    .semantics(mergeDescendants = true) { if (state != null) stateDescription = state },
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(if (isBigText) 32.dp else 24.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = homeText(16.sp, FontWeight.Medium))
                    Spacer(Modifier.height(4.dp))
                    Text(detail, style = homeText(14.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            FlowRow(Modifier.align(Alignment.End)) { buttons() }
        }
    }
}

@Composable
private fun ItemButton(text: String, onClick: () -> Unit) {
    TextButton(onClick) { Text(text, style = homeText(14.sp, FontWeight.Medium)) }
}
