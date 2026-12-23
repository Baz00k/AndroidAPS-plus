package app.aaps.plus.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
internal fun DoseCards(state: HomeState, narrow: Boolean, onAction: (HomeAction) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InsulinCard(state, narrow, { onAction(HomeAction.INSULIN) }, Modifier.weight(1f).fillMaxHeight())
        CarbsCard(state.carbs, narrow, { onAction(HomeAction.CARBS) }, Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun InsulinCard(state: HomeState, narrow: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val recordOnly = state.availabilityOf(HomeAction.INSULIN) == Availability.RecordOnly
    val units = state.insulinOnBoard?.let { "%.2f".format(Locale.getDefault(), it) }
    DoseCard(
        onClick = onClick,
        icon = HomeIcons.Syringe,
        action = stringResource(if (recordOnly) R.string.home_log_insulin else R.string.home_insulin),
        longAction = recordOnly,
        footColor = homeColors.insulin,
        onFootColor = homeColors.onInsulin,
        modifier = modifier
    ) {
        Amount(
            value = units,
            unit = stringResource(R.string.home_unit_insulin),
            label = stringResource(R.string.home_on_board),
            spoken = units?.let { stringResource(R.string.home_a11y_insulin_on_board, it) } ?: stringResource(R.string.home_a11y_insulin_unknown),
            size = largeText(26, 0.5f),
            narrow = narrow
        )
    }
}

@Composable
private fun CarbsCard(carbs: Carbs, narrow: Boolean, onClick: () -> Unit, modifier: Modifier) {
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
            narrow = narrow
        ) else {
            Amount(
                value = "%d".format(Locale.getDefault(), required),
                unit = stringResource(R.string.home_unit_carbs),
                label = stringResource(R.string.home_required),
                spoken = stringResource(R.string.home_a11y_carbs_required, required),
                size = largeText(22, 0.6f),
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

/** A value and the action that changes it, as one button. */
@Composable
private fun DoseCard(
    onClick: () -> Unit,
    icon: ImageVector,
    action: String,
    longAction: Boolean,
    footColor: Color,
    onFootColor: Color,
    modifier: Modifier,
    value: @Composable ColumnScope.() -> Unit
) {
    val big = isBigText
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = homeColors.card,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, homeColors.cardEdge),
        modifier = modifier.semantics { role = Role.Button }
    ) {
        Column {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = if (big) 110.dp else 51.dp)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = if (big) Arrangement.Top else Arrangement.Center,
                content = value
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(footColor)
                    .heightIn(min = if (big) 48.dp else 40.dp)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!(big && longAction)) Icon(icon, contentDescription = null, tint = onFootColor, modifier = Modifier.size(if (big) 32.dp else 24.dp))
                Text(action, style = homeText(if (big && longAction) 14.sp else 16.sp, FontWeight.Medium), color = onFootColor)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Amount(value: String?, unit: String, label: String, spoken: String, size: TextUnit, narrow: Boolean) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = if (isBigText) 1 else Int.MAX_VALUE) {
        Text(
            text = if (value == null) buildAnnotatedString { append(stringResource(R.string.home_unknown)) } else buildAnnotatedString {
                append(value)
                withStyle(SpanStyle(fontSize = 0.7.em, fontWeight = FontWeight.Normal)) { append("\u00A0$unit") }
            },
            style = homeText(size, FontWeight.Medium),
            maxLines = 1,
            modifier = Modifier
                .alignByBaseline()
                .semantics { contentDescription = spoken }
        )
        Text(
            text = label,
            style = homeText(if (narrow && !isBigText) 12.sp else 14.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier
                .alignByBaseline()
                .clearAndSetSemantics { }
        )
    }
}
