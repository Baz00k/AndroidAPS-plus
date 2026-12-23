package app.aaps.plus.home.shots.variants.open

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Report
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.aaps.plus.home.AutomaticBolus
import app.aaps.plus.home.EntryTarget
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeDestination
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.ONE_LINE_SCALE
import app.aaps.plus.home.R
import app.aaps.plus.home.SupplyKind
import app.aaps.plus.home.SupplyLevel
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.units
import app.aaps.plus.home.valueText
import app.aaps.core.ui.compose.LocalProfileUtil
import kotlin.math.roundToInt

/** What is in the body, where glucose is heading and what the pump still holds. All are built alike and stay where they are. */
@Composable
internal fun Figures(state: HomeState, graph: GraphData, narrow: Boolean, callbacks: HomeCallbacks) {
    val figures = listOf<@Composable (Modifier) -> Unit>(
        { InsulinOnBoard(state, { callbacks.onUse(EntryTarget.InsulinOnBoard) }, it) },
        { Figure(stringResource(R.string.home_graph_cob), state.carbs.onBoard?.let { grams -> "${grams.roundToInt()}" }, stringResource(R.string.home_unit_carbs), it) },
        { Figure(stringResource(R.string.home_graph_forecast), forecast(graph), unit = null, it) },
        { Supplies(state, narrow, { callbacks.onOpen(HomeDestination.SUPPLIES) }, it) }
    )
    Column(verticalArrangement = Arrangement.spacedBy(Grid.gap)) {
        for (row in figures.chunked(if (isBigText) 2 else 4)) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Grid.gap)) {
            for (figure in row) figure(Modifier.weight(1f))
        }
    }
}

@Composable
private fun Figure(
    label: String,
    value: String?,
    unit: String?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    progress: Float? = null,
    sign: @Composable (() -> Unit)? = null
) = Column(if (onClick == null) modifier else modifier.clickable(role = Role.Button, onClick = onClick)) {
    Text(label, style = Type.text, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        sign?.invoke()
        val small = Type.text.fontSize
        Text(
            text = buildAnnotatedString {
                append(value ?: stringResource(R.string.home_unknown))
                if (value != null && unit != null) withStyle(SpanStyle(fontSize = small, fontWeight = FontWeight.Normal)) { append("\u00A0$unit") }
            },
            style = Type.value,
            maxLines = 1,
            softWrap = false
        )
    }
    // Lies in the gap below the figures, so that it moves nothing.
    if (progress != null) Box(Modifier.fillMaxWidth().height(0.dp).wrapContentHeight(Alignment.Top, unbounded = true)) {
        LinearProgressIndicator(
            progress = { progress },
            color = clinical.insulin,
            trackColor = clinical.insulinFill,
            strokeCap = StrokeCap.Round,
            gapSize = 2.dp,
            drawStopIndicator = {},
            modifier = Modifier.fillMaxWidth().height(4.dp)
        )
    }
}

/** While the loop gives a bolus the label says how much is coming. Its details and Stop are behind the figure. */
@Composable
private fun InsulinOnBoard(state: HomeState, onClick: () -> Unit, modifier: Modifier) {
    val bolus = state.automaticBolus?.takeUnless { it is AutomaticBolus.Ended }
    val iob = stringResource(R.string.home_graph_iob)
    Figure(
        label = bolus?.amount?.let { "$iob +${units(it)}" } ?: iob,
        value = state.insulinOnBoard?.let(::units),
        unit = stringResource(R.string.home_unit_insulin),
        modifier = modifier,
        onClick = onClick,
        progress = when (bolus) {
            null                      -> null
            is AutomaticBolus.Running -> (bolus.given / bolus.amount).toFloat()
            else                      -> 0f
        }
    )
}

/** The reservoir, or the supply that needs attention most. */
@Composable
private fun Supplies(state: HomeState, narrow: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val due = state.therapy.supplies.filter { it.level != SupplyLevel.OK }
    val shown = due.firstOrNull() ?: state.therapy.supplies.firstOrNull { it.kind == SupplyKind.RESERVOIR }
    val text = shown?.valueText()
    Figure(
        label = stringResource((shown?.kind ?: SupplyKind.RESERVOIR).label) + if (due.size > 1 && !narrow && LocalDensity.current.fontScale <= ONE_LINE_SCALE) " +${due.size - 1}" else "",
        value = text?.substringBefore(' '),
        unit = text?.substringAfter(' ', "")?.ifEmpty { null },
        modifier = modifier,
        onClick = onClick,
        sign = due.firstOrNull()?.let { worst ->
            {
                val critical = worst.level == SupplyLevel.CRITICAL
                Icon(
                    imageVector = if (critical) Icons.Filled.Report else Icons.Outlined.WarningAmber,
                    contentDescription = worst.note?.let { stringResource(it) },
                    tint = if (critical) clinical.low else clinical.warning,
                    modifier = Modifier.size(growing(20.dp))
                )
            }
        }
    )
}

/** Where the loop expects glucose at the end of its forecast. Beyond what it reckons with it only says "or lower" and "or higher". */
@Composable
private fun forecast(graph: GraphData): String? {
    val end = graph.forecast.lastOrNull()?.value ?: return null
    val profileUtil = LocalProfileUtil.current
    return when {
        end < 40  -> "<" + profileUtil.fromMgdlToStringInUnits(40.0)
        end > 400 -> ">" + profileUtil.fromMgdlToStringInUnits(400.0)
        else      -> profileUtil.fromMgdlToStringInUnits(end)
    }
}
