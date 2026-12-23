package app.aaps.plus.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationImportant
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationImportant
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.stringResource as upstreamString

/** The bell with the count, or [spelledOut] in its place. Both open the alerts. */
@Composable
internal fun AlertsButton(alerts: Alerts, spelledOut: Alert?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val spoken = listOfNotNull(
        if (alerts.count == 0) stringResource(R.string.home_no_alerts) else pluralStringResource(R.plurals.home_alerts, alerts.count, alerts.count),
        when (alerts.urgency) {
            AlertUrgency.URGENT     -> upstreamString(CoreUiStrings.critical)
            AlertUrgency.WARNING    -> upstreamString(CoreUiStrings.warning)
            AlertUrgency.INFO, null -> null
        },
        spelledOut?.text,
        if (alerts.toFix > 0) pluralStringResource(R.plurals.home_a11y_to_fix, alerts.toFix, alerts.toFix) else null
    ).joinToString(", ")
    if (spelledOut == null) Bell(alerts, spoken, onClick, modifier) else SpelledOut(alerts, spelledOut, spoken, onClick, modifier)
}

@Composable
private fun Bell(alerts: Alerts, spoken: String, onClick: () -> Unit, modifier: Modifier) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.semantics { role = Role.Button }
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .widthIn(min = 48.dp)
                .padding(horizontal = 12.dp)
                .clearAndSetSemantics { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            WithDot(shown = alerts.toFix > 0, color = homeColors.warning, edge = homeColors.page) {
                Icon(
                    imageVector = when (alerts.urgency) {
                        AlertUrgency.URGENT     -> Icons.Filled.NotificationImportant
                        AlertUrgency.WARNING    -> Icons.Outlined.NotificationImportant
                        AlertUrgency.INFO, null -> Icons.Outlined.Notifications
                    },
                    contentDescription = null,
                    tint = alerts.urgency.color,
                    modifier = Modifier.size(if (isBigText) 32.dp else 24.dp)
                )
            }
            if (alerts.count > 0) Text("${alerts.count}", style = homeText(16.sp, FontWeight.Medium), maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun SpelledOut(alerts: Alerts, alert: Alert, spoken: String, onClick: () -> Unit, modifier: Modifier) {
    // The row must not grow, so two lines of the text have to fit it.
    val style = homeText(largeText(14, 0.6f), FontWeight.Medium)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = homeColors.act,
        contentColor = homeColors.onAct,
        modifier = modifier.semantics { role = Role.Button }
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 40.dp)
                .padding(horizontal = 12.dp)
                .clearAndSetSemantics { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            WithDot(shown = alerts.toFix > 0, color = homeColors.onAct, edge = homeColors.act) {
                Icon(Icons.Filled.Report, contentDescription = null, modifier = Modifier.size(if (isBigText) 28.dp else 24.dp))
            }
            Text(alert.text.replace('\n', ' '), style = style, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (alerts.count > 1) Text("+${alerts.count - 1}", style = style, maxLines = 1, softWrap = false)
        }
    }
}

/** The dot says that something is to fix, without counting it. */
@Composable
private fun WithDot(shown: Boolean, color: Color, edge: Color, icon: @Composable () -> Unit) {
    Box {
        icon()
        if (shown) Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset(x = 3.dp, y = (-3).dp)
                .size(12.dp)
                .background(color, CircleShape)
                .border(2.dp, edge, CircleShape)
        )
    }
}

internal val AlertUrgency.icon: ImageVector
    get() = when (this) {
        AlertUrgency.URGENT  -> Icons.Filled.Report
        AlertUrgency.WARNING -> Icons.Outlined.WarningAmber
        AlertUrgency.INFO    -> Icons.Outlined.Info
    }

internal val AlertUrgency?.color: Color
    @Composable get() = when (this) {
        AlertUrgency.URGENT     -> homeColors.critical
        AlertUrgency.WARNING    -> homeColors.warning
        AlertUrgency.INFO, null -> MaterialTheme.colorScheme.onSurface
    }
