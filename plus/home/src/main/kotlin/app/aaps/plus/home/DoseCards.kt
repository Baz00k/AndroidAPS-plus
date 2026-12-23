package app.aaps.plus.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.util.Locale

/** [width] is what both cards share. */
@Composable
internal fun DoseCards(state: HomeState, width: Dp, narrow: Boolean, onAction: (HomeAction) -> Unit, onInsulinOnBoard: () -> Unit, modifier: Modifier = Modifier) {
    val room = (width - GAP) / 2 - CARD_PADDING * 2
    Row(modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(GAP)) {
        InsulinCard(state, room, narrow, { onAction(HomeAction.INSULIN) }, onInsulinOnBoard, Modifier.weight(1f).fillMaxHeight())
        CarbsCard(state.carbs, room, narrow, { onAction(HomeAction.CARBS) }, Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun InsulinCard(state: HomeState, room: Dp, narrow: Boolean, onClick: () -> Unit, onInsulinOnBoard: () -> Unit, modifier: Modifier) {
    val recordOnly = state.availabilityOf(HomeAction.INSULIN) == Availability.RecordOnly
    val units = state.insulinOnBoard?.let(::units)
    val spoken = units?.let { stringResource(R.string.home_a11y_insulin_on_board, it) } ?: stringResource(R.string.home_a11y_insulin_unknown)
    val automatic = state.automaticBolus?.takeUnless { it is AutomaticBolus.Ended }
    DoseCard(
        onClick = onClick,
        icon = HomeIcons.Syringe,
        action = stringResource(if (recordOnly) R.string.home_log_insulin else R.string.home_insulin),
        longAction = recordOnly,
        footColor = homeColors.insulin,
        onFootColor = homeColors.onInsulin,
        modifier = modifier,
        onValueClick = onInsulinOnBoard.takeIf { automatic != null }
    ) {
        if (automatic != null) AutomaticBolusValue(units, automatic, spoken, room)
        else Amount(
            value = units,
            unit = stringResource(R.string.home_unit_insulin),
            label = stringResource(R.string.home_on_board),
            spoken = spoken,
            size = largeText(26, 0.5f),
            room = room,
            narrow = narrow
        )
    }
}

@Composable
private fun CarbsCard(carbs: Carbs, room: Dp, narrow: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val required = carbs.required
    val grams = carbs.onBoard?.let { "%.0f".format(Locale.getDefault(), it) }
    val spokenOnBoard = grams?.let { stringResource(R.string.home_a11y_carbs_on_board, it) } ?: stringResource(R.string.home_a11y_carbs_unknown)
    DoseCard(
        onClick = onClick,
        icon = Icons.Filled.Restaurant,
        action = stringResource(R.string.home_carbs),
        longAction = false,
        footColor = if (required != null) homeColors.act else homeColors.carbs,
        onFootColor = if (required != null) homeColors.onAct else homeColors.onCarbs,
        modifier = modifier
    ) {
        if (required == null) Amount(
            value = grams,
            unit = stringResource(R.string.home_unit_carbs),
            label = stringResource(R.string.home_on_board),
            spoken = spokenOnBoard,
            size = largeText(26, 0.5f),
            room = room,
            narrow = narrow
        ) else {
            Amount(
                value = "%d".format(Locale.getDefault(), required),
                unit = stringResource(R.string.home_unit_carbs),
                label = stringResource(R.string.home_required),
                spoken = stringResource(R.string.home_a11y_carbs_required, required),
                size = largeText(22, 0.6f),
                room = room,
                narrow = narrow
            )
            Text(
                text = stringResource(R.string.home_carbs_on_board, grams ?: stringResource(R.string.home_unknown)),
                style = homeText(12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { contentDescription = spokenOnBoard }
            )
        }
    }
}

/** A value and the action that changes it, as one button, or as two of the same size with [onValueClick]. */
@Composable
private fun DoseCard(
    onClick: () -> Unit,
    icon: ImageVector,
    action: String,
    longAction: Boolean,
    footColor: Color,
    onFootColor: Color,
    modifier: Modifier,
    onValueClick: (() -> Unit)? = null,
    value: @Composable ColumnScope.() -> Unit
) {
    val big = isBigText
    val shape = RoundedCornerShape(16.dp)
    val border = BorderStroke(1.dp, homeColors.cardEdge)
    val card = @Composable { valueModifier: Modifier, footModifier: Modifier ->
        Column {
            Column(
                modifier = valueModifier
                    .weight(1f)
                    .heightIn(min = if (big) 110.dp else 51.dp)
                    .padding(horizontal = CARD_PADDING, vertical = 4.dp),
                verticalArrangement = if (big) Arrangement.Top else Arrangement.Center,
                content = value
            )
            Row(
                modifier = footModifier
                    .fillMaxWidth()
                    .background(footColor)
                    .heightIn(min = if (big) 48.dp else 40.dp)
                    .padding(horizontal = CARD_PADDING, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!(big && longAction)) Icon(icon, contentDescription = null, tint = onFootColor, modifier = Modifier.size(if (big) 32.dp else 24.dp))
                Text(action, style = homeText(if (big && longAction) 14.sp else 16.sp, FontWeight.Medium), color = onFootColor)
            }
        }
    }
    if (onValueClick == null) Surface(
        onClick = onClick,
        shape = shape,
        color = homeColors.card,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = border,
        modifier = modifier.semantics { role = Role.Button }
    ) { card(Modifier, Modifier) }
    else Surface(modifier.semantics { isTraversalGroup = true }, shape = shape, color = homeColors.card, contentColor = MaterialTheme.colorScheme.onSurface, border = border) {
        card(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onValueClick), Modifier.clickable(role = Role.Button, onClick = onClick))
    }
}

/** [room] is the width that is left for the text. */
@Composable
internal fun Amount(value: String?, unit: String, label: String, spoken: String, size: TextUnit, room: Dp, narrow: Boolean) {
    val valueStyle = homeText(size, FontWeight.Medium)
    val labelStyle = homeText(if (narrow && !isBigText) 12.sp else 14.sp)
    val amount = if (value == null) AnnotatedString(stringResource(R.string.home_unknown)) else buildAnnotatedString {
        append(value)
        withStyle(SpanStyle(fontSize = 0.7.em, fontWeight = FontWeight.Normal)) { append("\u00A0$unit") }
    }
    val valueText = @Composable { modifier: Modifier -> Text(amount, style = valueStyle, maxLines = 1, modifier = modifier.semantics { contentDescription = spoken }) }
    val labelText = @Composable { modifier: Modifier ->
        Text(label, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = modifier.clearAndSetSemantics { })
    }
    val measurer = rememberTextMeasurer()
    val oneLine = with(LocalDensity.current) {
        fontScale <= ONE_LINE_SCALE && measurer.measure(amount, valueStyle).size.width + LABEL_GAP.toPx() + measurer.measure(label, labelStyle).size.width <= room.toPx()
    }
    // Not a FlowRow: it does not tell the row that makes both cards equally high about its second line.
    if (oneLine) Row(horizontalArrangement = Arrangement.spacedBy(LABEL_GAP)) {
        valueText(Modifier.alignByBaseline())
        labelText(Modifier.alignByBaseline())
    } else Column {
        valueText(Modifier)
        labelText(Modifier)
    }
}

internal fun units(amount: Double): String = "%.2f".format(Locale.getDefault(), amount)

private val GAP = 8.dp
private val CARD_PADDING = 12.dp
private val LABEL_GAP = 6.dp
