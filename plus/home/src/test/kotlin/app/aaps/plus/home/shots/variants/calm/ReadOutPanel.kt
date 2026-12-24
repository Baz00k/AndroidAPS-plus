package app.aaps.plus.home.shots.variants.calm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.aaps.core.data.time.T
import app.aaps.plus.home.R
import app.aaps.plus.home.graph.ForecastKind
import app.aaps.plus.home.graph.ReadOut
import app.aaps.plus.home.graph.formatGrams
import app.aaps.plus.home.graph.formatUnits
import app.aaps.plus.home.largeText
import app.aaps.plus.home.shots.variants.grid.GridSize
import app.aaps.plus.home.shots.variants.grid.duration
import app.aaps.plus.home.shots.variants.grid.isLargeText
import app.aaps.plus.home.shots.variants.grid.labelStyle

/** What the graph says about the held moment: time and glucose as large as the figures of the tiles, all else in their two columns. */
@Composable
internal fun ReadOutPanel(moment: ReadOut, words: WideGraphWords, modifier: Modifier = Modifier) {
    val parts = parts(moment, words)
    Surface(
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 3.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = GridSize.tilePadding, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val figure = figureStyles.first().copy(fontSize = largeText(22, 0.6f))
            Columns(
                first = { Text(words.clock(moment.time), style = figure, maxLines = 1) },
                second = {
                    val name = if (moment.ahead) R.string.home_graph_forecast else R.string.home_graph_glucose
                    Text(stringResource(name), style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.weight(1f).alignByBaseline())
                    Text(moment.glucose?.let { if (moment.ahead) forecastFigure(it) else words.glucose(it) } ?: stringResource(R.string.home_unknown), style = figure, maxLines = 1, modifier = Modifier.alignByBaseline())
                }
            )
            val (long, short) = parts.partition { isTooLong(it) }
            for (row in short.chunked(2)) Columns(first = { Part(row.first()) }, second = { row.getOrNull(1)?.let { Part(it) } })
            for (part in long) Row { Part(part) }
        }
    }
}

/** For one of two columns. */
@Composable
private fun isTooLong(part: Pair<String, String>): Boolean {
    if (isLargeText) return false
    val column = (LocalWindowInfo.current.containerDpSize.width - GridSize.margin * 2 - GridSize.tilePadding * 4) / 2
    val measurer = rememberTextMeasurer()
    val width = measurer.measure(part.first, labelStyle).size.width + measurer.measure(part.second, partStyle).size.width
    return with(LocalDensity.current) { width.toDp() } + PART_GAP > column
}

/** The columns of the tiles, or one where large text needs the width. */
@Composable
private fun Columns(first: @Composable RowScope.() -> Unit, second: @Composable RowScope.() -> Unit) {
    if (isLargeText) Column {
        Row(content = first)
        Row(content = second)
    } else Row(horizontalArrangement = Arrangement.spacedBy(GridSize.tilePadding * 2)) {
        Row(Modifier.weight(1f).alignByBaseline(), content = first)
        Row(Modifier.weight(1f).alignByBaseline(), content = second)
    }
}

@Composable
private fun RowScope.Part(part: Pair<String, String>) {
    Text(part.first, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).alignByBaseline())
    Spacer(Modifier.width(PART_GAP))
    Text(part.second, style = partStyle, softWrap = false, modifier = Modifier.alignByBaseline())
}

@Composable
private fun parts(moment: ReadOut, words: WideGraphWords): List<Pair<String, String>> {
    val unknown = stringResource(R.string.home_unknown)
    @Composable fun units(value: Double) = stringResource(R.string.home_graph_units, formatUnits(value))
    @Composable fun grams(value: Double) = stringResource(R.string.home_graph_grams, formatGrams(value))
    return buildList {
        for ((kind, mgdl) in moment.otherForecasts) add(stringResource(kind.label) to forecastFigure(mgdl))
        if (moment.ahead) return@buildList
        for (measured in moment.bloodGlucose) add(stringResource(if (measured.calibration) R.string.home_entry_calibration else R.string.home_graph_finger_stick) to words.glucose(measured.mgdl))
        add(stringResource(R.string.home_graph_iob) to (moment.insulinOnBoard?.let { units(it) } ?: unknown))
        add(stringResource(R.string.home_graph_cob) to (moment.carbsOnBoard?.let { grams(it) } ?: unknown))
        add(stringResource(R.string.home_graph_basal) to (moment.basal?.let { stringResource(R.string.home_graph_rate, formatUnits(it)) } ?: unknown))
        for (bolus in moment.boluses) add(stringResource(if (bolus.automatic) R.string.home_graph_automatic_bolus else R.string.home_graph_bolus) to units(bolus.units))
        for (bolus in moment.extendedBoluses) add(stringResource(R.string.home_entry_extended_bolus) to stringResource(R.string.home_graph_over, units(bolus.units), duration(T.msecs(bolus.to - bolus.from).mins().toInt())))
        for (entry in moment.carbs) add(stringResource(R.string.home_carbs) to grams(entry.grams))
        for ((kind, value) in moment.lanes) add(words.lanes.name(kind) to (value?.let { words.lanes.value(kind, it) } ?: unknown))
    }
}

private val ForecastKind.label: Int
    get() = when (this) {
        ForecastKind.CARBS            -> R.string.home_forecast_carbs
        ForecastKind.FASTER_CARBS     -> R.string.home_forecast_faster_carbs
        ForecastKind.UNANNOUNCED_MEAL -> R.string.home_forecast_unannounced
        ForecastKind.INSULIN_ONLY     -> R.string.home_forecast_insulin
        ForecastKind.ZERO_BASAL       -> R.string.home_forecast_zero_basal
    }

private val partStyle: TextStyle @Composable get() = labelStyle.copy(fontWeight = FontWeight.Medium)
private val PART_GAP = 8.dp
